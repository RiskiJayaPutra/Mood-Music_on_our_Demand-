package com.mood.app.ui.theme

import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import com.mood.app.domain.model.AppThemeMode
import com.mood.app.ui.motion.LocalReducedMotion

val LocalMoodSemanticColors = staticCompositionLocalOf { MoodSemanticColors() }
val LocalForcedDarkColorScheme = staticCompositionLocalOf<ColorScheme?> { null }
private val LocalForcedDarkSemanticColors = staticCompositionLocalOf { MoodSemanticColors() }

/**
 * Forces dark Material 3 color tokens and semantic colors for immersive dark subtrees
 * (such as [com.mood.app.feature.player.NowPlayingScreen] and [com.mood.app.feature.auth.AuthScreen])
 * even when the rest of the app is rendered in [AppThemeMode.LIGHT].
 */
@Composable
fun ForceDarkContent(content: @Composable () -> Unit) {
    val darkScheme = LocalForcedDarkColorScheme.current ?: MaterialTheme.colorScheme
    val darkSemantic = LocalForcedDarkSemanticColors.current
    MaterialTheme(
        colorScheme = darkScheme,
        typography = MoodTypography,
    ) {
        CompositionLocalProvider(
            LocalMoodSemanticColors provides darkSemantic,
            LocalContentColor provides darkScheme.onSurface,
            content = content,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
private val SoftMoodRippleConfiguration = RippleConfiguration(
    rippleAlpha = RippleAlpha(
        draggedAlpha = 0.08f,
        focusedAlpha = 0.08f,
        hoveredAlpha = 0.04f,
        pressedAlpha = 0.05f,
    ),
)

/**
 * Material 3 theme for MOOD supporting DARK (default), true OLED AMOLED (#000000), and LIGHT modes,
 * smooth mood-adaptive accent colors, softened touch ripples, and system reduced-motion preferences.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MoodTheme(
    activeMoodAccent: Color = MoodColors.DefaultAccent,
    themeMode: AppThemeMode = AppThemeMode.DARK,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val reducedMotion = remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }.getOrDefault(false)
    }

    val animatedAccent = animateColorAsState(
        targetValue = activeMoodAccent,
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else 350),
        label = "MoodAccentColor",
    ).value

    val darkFallbackScheme = run {
        val adaptivePrimaryContainer = lerp(MoodColors.SurfaceVariant, animatedAccent, 0.24f)
        darkColorScheme(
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
    }

    val colorScheme = when (themeMode) {
        AppThemeMode.DARK -> darkFallbackScheme

        AppThemeMode.AMOLED -> {
            val adaptivePrimaryContainer = lerp(MoodColors.AmoledSurfaceVariant, animatedAccent, 0.24f)
            darkColorScheme(
                primary = animatedAccent,
                onPrimary = MoodColors.OnAccent,
                primaryContainer = adaptivePrimaryContainer,
                onPrimaryContainer = MoodColors.TextPrimary,
                secondary = animatedAccent.copy(alpha = 0.85f),
                onSecondary = MoodColors.OnAccent,
                background = MoodColors.AmoledBackground,
                onBackground = MoodColors.TextPrimary,
                surface = MoodColors.AmoledElevatedSurface,
                onSurface = MoodColors.TextPrimary,
                surfaceVariant = MoodColors.AmoledSurfaceVariant,
                onSurfaceVariant = MoodColors.TextSecondary,
                outline = MoodColors.AmoledOutlineSubtle,
                error = MoodColors.Error,
                onError = MoodColors.OnError,
            )
        }

        AppThemeMode.LIGHT -> {
            // Deepen bright dark-surface accents slightly so text/icons stay crisp on white cards.
            val lightPrimary = lerp(animatedAccent, Color.Black, 0.16f)
            val lightPrimaryContainer = lerp(MoodColors.LightElevatedSurface, animatedAccent, 0.20f)
            lightColorScheme(
                primary = lightPrimary,
                onPrimary = Color.White,
                primaryContainer = lightPrimaryContainer,
                onPrimaryContainer = MoodColors.LightTextPrimary,
                secondary = lightPrimary.copy(alpha = 0.85f),
                onSecondary = Color.White,
                background = MoodColors.LightBackground,
                onBackground = MoodColors.LightTextPrimary,
                surface = MoodColors.LightElevatedSurface,
                onSurface = MoodColors.LightTextPrimary,
                surfaceVariant = MoodColors.LightSurfaceVariant,
                onSurfaceVariant = MoodColors.LightTextSecondary,
                outline = MoodColors.LightOutlineSubtle,
                error = MoodColors.LightError,
                onError = MoodColors.LightOnError,
            )
        }
    }

    val forcedDarkScheme = when (themeMode) {
        AppThemeMode.DARK, AppThemeMode.AMOLED -> colorScheme
        AppThemeMode.LIGHT -> darkFallbackScheme
    }

    val semanticColors = when (themeMode) {
        AppThemeMode.DARK -> MoodSemanticColors()
        AppThemeMode.AMOLED -> MoodSemanticColors(
            likedHeart = MoodColors.LikedHeart,
            shimmerBase = MoodColors.AmoledShimmerBase,
            shimmerHighlight = MoodColors.AmoledShimmerHighlight,
            elevatedCard = MoodColors.AmoledElevatedSurface,
        )
        AppThemeMode.LIGHT -> MoodSemanticColors(
            likedHeart = MoodColors.LikedHeart,
            shimmerBase = MoodColors.LightShimmerBase,
            shimmerHighlight = MoodColors.LightShimmerHighlight,
            elevatedCard = MoodColors.LightElevatedSurface,
        )
    }

    val forcedDarkSemanticColors = when (themeMode) {
        AppThemeMode.AMOLED -> semanticColors
        AppThemeMode.DARK, AppThemeMode.LIGHT -> MoodSemanticColors()
    }

    CompositionLocalProvider(
        LocalMoodSemanticColors provides semanticColors,
        LocalForcedDarkColorScheme provides forcedDarkScheme,
        LocalForcedDarkSemanticColors provides forcedDarkSemanticColors,
        LocalRippleConfiguration provides SoftMoodRippleConfiguration,
        LocalReducedMotion provides reducedMotion,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = MoodTypography,
            content = content,
        )
    }
}
