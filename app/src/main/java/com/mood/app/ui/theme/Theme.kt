package com.mood.app.ui.theme

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import com.mood.app.domain.model.AppThemeMode
import com.mood.app.domain.model.MoodCategory
import com.mood.app.ui.motion.LocalReducedMotion

val LocalIsDarkTheme = staticCompositionLocalOf { true }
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
        shapes = MoodShapes,
    ) {
        CompositionLocalProvider(
            LocalIsDarkTheme provides true,
            LocalMoodSemanticColors provides darkSemantic,
            LocalContentColor provides darkScheme.onSurface,
            content = content,
        )
    }
}

private val MonochromeDarkColorScheme = darkColorScheme(
    primary = Color(0xFFF5F7FA),
    onPrimary = Color(0xFF090A0D),
    primaryContainer = Color(0xFF1E222B),
    onPrimaryContainer = Color(0xFFF5F7FA),
    secondary = Color(0xFFD2D7E0),
    onSecondary = Color(0xFF090A0D),
    background = Color(0xFF090A0D),
    onBackground = Color(0xFFF5F7FA),
    surface = Color(0xFF13161D),
    onSurface = Color(0xFFF5F7FA),
    surfaceVariant = Color(0xFF1B1F29),
    onSurfaceVariant = Color(0xFFA2AAB8),
    surfaceContainerLowest = Color(0xFF06070A),
    surfaceContainerLow = Color(0xFF0F1218),
    surfaceContainer = Color(0xFF13161D),
    surfaceContainerHigh = Color(0xFF1B1F29),
    surfaceContainerHighest = Color(0xFF232836),
    surfaceTint = Color.Transparent,
    outline = Color(0xFF5A6478),
    outlineVariant = Color(0xFF2B3140),
    error = MoodColors.Error,
    onError = MoodColors.OnError,
    errorContainer = MoodColors.DarkErrorContainer,
    onErrorContainer = MoodColors.DarkErrorOnContainer,
)

/**
 * Governed monochrome dark theme for critical system gates (e.g. [com.mood.app.ui.components.ForceUpdateScreen])
 * preserving semantic status tokens (success/warning/error/info) and MOOD shapes/typography.
 */
@Composable
fun ForceMonochromeDarkContent(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MonochromeDarkColorScheme,
        typography = MoodTypography,
        shapes = MoodShapes,
    ) {
        CompositionLocalProvider(
            LocalIsDarkTheme provides true,
            LocalMoodSemanticColors provides MoodSemanticColors(),
            LocalContentColor provides MonochromeDarkColorScheme.onSurface,
            content = content,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
private val SoftMoodRippleConfiguration = RippleConfiguration(
    rippleAlpha = RippleAlpha(
        draggedAlpha = 0.14f,
        focusedAlpha = 0.12f,
        hoveredAlpha = 0.08f,
        pressedAlpha = 0.12f,
    ),
)

/**
 * Resolves a WCAG AA (>= 4.5:1 against both `#FFFFFF` and [MoodColors.LightBackground]) primary
 * color for [AppThemeMode.LIGHT], preferring curated [MoodCategory] light tokens when matched.
 */
private fun resolveLightPrimary(accent: Color): Color {
    MoodCategory.entries.firstOrNull { it.accentColor(isLight = false) == accent }
        ?.let { return it.accentColor(isLight = true) }

    val minContrast = 4.5f
    fun meetsAa(candidate: Color): Boolean =
        candidate.contrastRatioWith(Color.White) >= minContrast &&
            candidate.contrastRatioWith(MoodColors.LightBackground) >= minContrast

    if (meetsAa(accent)) return accent

    var lo = 0f
    var hi = 1f
    repeat(12) {
        val mid = (lo + hi) * 0.5f
        val candidate = lerp(accent, Color.Black, mid)
        if (meetsAa(candidate)) {
            hi = mid
        } else {
            lo = mid
        }
    }
    return lerp(accent, Color.Black, hi)
}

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
    fun readReducedMotion(): Boolean = runCatching {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        ) == 0f
    }.getOrDefault(false)

    var reducedMotion by remember(context) { mutableStateOf(readReducedMotion()) }
    DisposableEffect(context) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reducedMotion = readReducedMotion()
            }
        }
        val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
        runCatching {
            context.contentResolver.registerContentObserver(uri, false, observer)
        }
        onDispose {
            runCatching { context.contentResolver.unregisterContentObserver(observer) }
        }
    }

    val isDarkTheme = themeMode != AppThemeMode.LIGHT
    val transitionDuration = if (reducedMotion) 0 else 350

    val animatedAccent = animateColorAsState(
        targetValue = activeMoodAccent,
        animationSpec = tween(durationMillis = transitionDuration),
        label = "MoodAccentColor",
    ).value

    val targetLightPrimary = remember(activeMoodAccent) {
        resolveLightPrimary(activeMoodAccent)
    }
    val animatedLightPrimary = animateColorAsState(
        targetValue = targetLightPrimary,
        animationSpec = tween(durationMillis = transitionDuration),
        label = "MoodLightPrimaryColor",
    ).value

    val darkFallbackScheme = run {
        val adaptivePrimaryContainer = lerp(MoodColors.SurfaceVariant, animatedAccent, 0.24f)
        val darkSecondary = lerp(animatedAccent, MoodColors.TextPrimary, 0.15f)
        darkColorScheme(
            primary = animatedAccent,
            onPrimary = animatedAccent.bestContrastInk(),
            primaryContainer = adaptivePrimaryContainer,
            onPrimaryContainer = MoodColors.TextPrimary,
            secondary = darkSecondary,
            onSecondary = darkSecondary.bestContrastInk(),
            background = MoodColors.Background,
            onBackground = MoodColors.TextPrimary,
            surface = MoodColors.ElevatedSurface,
            onSurface = MoodColors.TextPrimary,
            surfaceVariant = MoodColors.SurfaceVariant,
            onSurfaceVariant = MoodColors.TextSecondary,
            surfaceContainerLowest = MoodColors.DarkSurfaceContainerLowest,
            surfaceContainerLow = MoodColors.DarkSurfaceContainerLow,
            surfaceContainer = MoodColors.DarkSurfaceContainer,
            surfaceContainerHigh = MoodColors.DarkSurfaceContainerHigh,
            surfaceContainerHighest = MoodColors.DarkSurfaceContainerHighest,
            surfaceTint = Color.Transparent,
            outline = MoodColors.OutlineControlDark,
            outlineVariant = MoodColors.OutlineVariantDark,
            error = MoodColors.Error,
            onError = MoodColors.OnError,
            errorContainer = MoodColors.DarkErrorContainer,
            onErrorContainer = MoodColors.DarkErrorOnContainer,
        )
    }

    val colorScheme = when (themeMode) {
        AppThemeMode.DARK -> darkFallbackScheme

        AppThemeMode.AMOLED -> {
            val adaptivePrimaryContainer = lerp(MoodColors.AmoledSurfaceVariant, animatedAccent, 0.24f)
            val amoledSecondary = lerp(animatedAccent, MoodColors.TextPrimary, 0.15f)
            darkColorScheme(
                primary = animatedAccent,
                onPrimary = animatedAccent.bestContrastInk(),
                primaryContainer = adaptivePrimaryContainer,
                onPrimaryContainer = MoodColors.TextPrimary,
                secondary = amoledSecondary,
                onSecondary = amoledSecondary.bestContrastInk(),
                background = MoodColors.AmoledBackground,
                onBackground = MoodColors.TextPrimary,
                surface = MoodColors.AmoledElevatedSurface,
                onSurface = MoodColors.TextPrimary,
                surfaceVariant = MoodColors.AmoledSurfaceVariant,
                onSurfaceVariant = MoodColors.TextSecondary,
                surfaceContainerLowest = MoodColors.AmoledSurfaceContainerLowest,
                surfaceContainerLow = MoodColors.AmoledSurfaceContainerLow,
                surfaceContainer = MoodColors.AmoledSurfaceContainer,
                surfaceContainerHigh = MoodColors.AmoledSurfaceContainerHigh,
                surfaceContainerHighest = MoodColors.AmoledSurfaceContainerHighest,
                surfaceTint = Color.Transparent,
                outline = MoodColors.OutlineControlAmoled,
                outlineVariant = MoodColors.OutlineVariantAmoled,
                error = MoodColors.Error,
                onError = MoodColors.OnError,
                errorContainer = MoodColors.AmoledErrorContainer,
                onErrorContainer = MoodColors.DarkErrorOnContainer,
            )
        }

        AppThemeMode.LIGHT -> {
            val lightPrimary = animatedLightPrimary
            val lightPrimaryContainer = lerp(MoodColors.LightElevatedSurface, lightPrimary, 0.14f)
            val lightSecondary = lerp(lightPrimary, Color.Black, 0.12f)
            lightColorScheme(
                primary = lightPrimary,
                onPrimary = Color.White,
                primaryContainer = lightPrimaryContainer,
                onPrimaryContainer = MoodColors.LightTextPrimary,
                secondary = lightSecondary,
                onSecondary = Color.White,
                background = MoodColors.LightBackground,
                onBackground = MoodColors.LightTextPrimary,
                surface = MoodColors.LightElevatedSurface,
                onSurface = MoodColors.LightTextPrimary,
                surfaceVariant = MoodColors.LightSurfaceVariant,
                onSurfaceVariant = MoodColors.LightTextSecondary,
                surfaceContainerLowest = MoodColors.LightSurfaceContainerLowest,
                surfaceContainerLow = MoodColors.LightSurfaceContainerLow,
                surfaceContainer = MoodColors.LightSurfaceContainer,
                surfaceContainerHigh = MoodColors.LightSurfaceContainerHigh,
                surfaceContainerHighest = MoodColors.LightSurfaceContainerHighest,
                surfaceTint = Color.Transparent,
                outline = MoodColors.OutlineControlLight,
                outlineVariant = MoodColors.OutlineVariantLight,
                error = MoodColors.LightError,
                onError = MoodColors.LightOnError,
                errorContainer = MoodColors.LightErrorContainer,
                onErrorContainer = MoodColors.LightErrorOnContainer,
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
            success = MoodColors.SuccessLight,
            successContainer = MoodColors.SuccessContainerLight,
            onSuccessContainer = MoodColors.OnSuccessContainerLight,
            warning = MoodColors.WarningLight,
            warningContainer = MoodColors.WarningContainerLight,
            onWarningContainer = MoodColors.OnWarningContainerLight,
            info = MoodColors.InfoLight,
            infoContainer = MoodColors.InfoContainerLight,
            onInfoContainer = MoodColors.OnInfoContainerLight,
        )
    }

    val forcedDarkSemanticColors = when (themeMode) {
        AppThemeMode.AMOLED -> semanticColors
        AppThemeMode.DARK, AppThemeMode.LIGHT -> MoodSemanticColors()
    }

    CompositionLocalProvider(
        LocalIsDarkTheme provides isDarkTheme,
        LocalMoodSemanticColors provides semanticColors,
        LocalForcedDarkColorScheme provides forcedDarkScheme,
        LocalForcedDarkSemanticColors provides forcedDarkSemanticColors,
        LocalRippleConfiguration provides SoftMoodRippleConfiguration,
        LocalReducedMotion provides reducedMotion,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = MoodTypography,
            shapes = MoodShapes,
            content = content,
        )
    }
}
