package com.mood.app.feature.player

import android.content.Context
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.palette.graphics.Palette
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.mood.app.ui.theme.MoodColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val SWATCH_NONE = 0

/** Dark-safe background and accent colors derived from album artwork. */
@Immutable
data class ArtworkPaletteColors(
    val backgroundTint: Color,
    val accent: Color,
)

/**
 * Extracts contrast-safe dark background and vivid accent colors from [artworkUrl] using Coil + Palette,
 * retaining the last resolved palette while loading and animating transitions smoothly.
 */
@Composable
fun rememberAnimatedArtworkPalette(
    artworkUrl: String?,
    fallbackAccent: Color,
): ArtworkPaletteColors {
    val context = LocalContext.current
    var resolvedPalette by remember {
        mutableStateOf(
            ArtworkPaletteColors(
                backgroundTint = MoodColors.Background,
                accent = fallbackAccent,
            ),
        )
    }

    LaunchedEffect(artworkUrl, fallbackAccent) {
        if (artworkUrl.isNullOrBlank()) {
            resolvedPalette = ArtworkPaletteColors(
                backgroundTint = MoodColors.Background,
                accent = fallbackAccent,
            )
            return@LaunchedEffect
        }

        val extracted = extractArtworkPalette(
            context = context,
            artworkUrl = artworkUrl,
            fallbackAccent = fallbackAccent,
        )
        resolvedPalette = extracted ?: ArtworkPaletteColors(
            backgroundTint = MoodColors.Background,
            accent = fallbackAccent,
        )
    }

    val animatedBackground by animateColorAsState(
        targetValue = resolvedPalette.backgroundTint,
        animationSpec = tween(durationMillis = 450),
        label = "ArtworkBackgroundTint",
    )
    val animatedAccent by animateColorAsState(
        targetValue = resolvedPalette.accent,
        animationSpec = tween(durationMillis = 450),
        label = "ArtworkAccentColor",
    )

    return ArtworkPaletteColors(
        backgroundTint = animatedBackground,
        accent = animatedAccent,
    )
}

internal suspend fun extractArtworkPalette(
    context: Context,
    artworkUrl: String,
    fallbackAccent: Color,
): ArtworkPaletteColors? = withContext(Dispatchers.IO) {
    runCatching {
        val request = ImageRequest.Builder(context)
            .data(artworkUrl)
            .size(128)
            .allowHardware(false)
            .build()
        val result = SingletonImageLoader.get(context).execute(request)
        val bitmap = (result as? SuccessResult)?.image?.toBitmap() ?: return@runCatching null

        withContext(Dispatchers.Default) {
            val palette = Palette.from(bitmap).generate()
            palette.toContrastSafeColors(fallbackAccent = fallbackAccent)
        }
    }.getOrNull()
}

internal fun Palette.toContrastSafeColors(fallbackAccent: Color): ArtworkPaletteColors {
    val dominantArgb = getDominantColor(SWATCH_NONE).takeIf { it != SWATCH_NONE }
        ?: getMutedColor(SWATCH_NONE).takeIf { it != SWATCH_NONE }
        ?: getDarkVibrantColor(SWATCH_NONE).takeIf { it != SWATCH_NONE }
        ?: getVibrantColor(SWATCH_NONE).takeIf { it != SWATCH_NONE }

    val backgroundTint = if (dominantArgb != null) {
        val base = Color(dominantArgb)
        val luminance = (0.299f * base.red + 0.587f * base.green + 0.114f * base.blue)
            .coerceIn(0f, 1f)
        // Darken every extracted tone with a floor + luminance slope so white text stays readable.
        lerp(base, MoodColors.Background, (0.42f + 0.43f * luminance).coerceIn(0f, 1f))
    } else {
        MoodColors.Background
    }

    val accentArgb = getVibrantColor(SWATCH_NONE).takeIf { it != SWATCH_NONE }
        ?: getLightVibrantColor(SWATCH_NONE).takeIf { it != SWATCH_NONE }
        ?: getDarkVibrantColor(SWATCH_NONE).takeIf { it != SWATCH_NONE }
        ?: getMutedColor(SWATCH_NONE).takeIf { it != SWATCH_NONE }

    val accent = if (accentArgb != null) {
        val candidate = Color(accentArgb)
        val luminance = (0.299f * candidate.red + 0.587f * candidate.green + 0.114f * candidate.blue)
            .coerceIn(0f, 1f)
        if (luminance < 0.28f) lerp(candidate, Color.White, 0.35f) else candidate
    } else {
        fallbackAccent
    }

    return ArtworkPaletteColors(
        backgroundTint = backgroundTint,
        accent = accent,
    )
}

/**
 * Smoothstep multi-stop vertical gradient avoiding hard banding seams and muddy transparent-black midpoints.
 */
fun smoothVerticalGradientBrush(
    from: Color,
    to: Color,
    steps: Int = 24,
): Brush {
    val safeSteps = steps.coerceAtLeast(2)
    return Brush.verticalGradient(
        colorStops = Array(safeSteps + 1) { index ->
            val t = index / safeSteps.toFloat()
            val eased = t * t * (3f - 2f * t)
            t to lerp(from, to, eased)
        },
    )
}
