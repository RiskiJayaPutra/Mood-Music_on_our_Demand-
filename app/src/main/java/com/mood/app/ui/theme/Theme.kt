package com.mood.app.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

val LocalMoodSemanticColors = staticCompositionLocalOf { MoodSemanticColors() }

/**
 * Dark-first Material 3 theme for MOOD supporting smooth mood-adaptive accent colors.
 */
@Composable
fun MoodTheme(
    activeMoodAccent: Color = MoodColors.DefaultAccent,
    content: @Composable () -> Unit,
) {
    val animatedAccent = animateColorAsState(
        targetValue = activeMoodAccent,
        animationSpec = tween(durationMillis = 350),
        label = "MoodAccentColor",
    ).value

    val adaptivePrimaryContainer = lerp(MoodColors.SurfaceVariant, animatedAccent, 0.24f)

    val colorScheme = darkColorScheme(
        primary = animatedAccent,
        onPrimary = MoodColors.OnAccent,
        primaryContainer = adaptivePrimaryContainer,
        onPrimaryContainer = MoodColors.TextPrimary,
        secondary = animatedAccent.copy(alpha = 0.85f),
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

    CompositionLocalProvider(LocalMoodSemanticColors provides MoodSemanticColors()) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = MoodTypography,
            content = content,
        )
    }
}
