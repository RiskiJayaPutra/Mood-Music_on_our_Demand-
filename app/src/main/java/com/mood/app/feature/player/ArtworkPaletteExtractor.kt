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
import androidx.compose.ui.geometry.Offset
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
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val SWATCH_NONE = 0
private const val PALETTE_CACHE_MAX_ENTRIES = 64

/** Dark-safe background, ambient glow, and vivid accent colors derived from album artwork. */
@Immutable
data class ArtworkPaletteColors(
    val backgroundTint: Color,
    val accent: Color,
    val glowTint: Color = backgroundTint,
)

/**
 * Thread-safe bounded LRU cache for extracted artwork palettes so swiping back and forth
 * between tracks in a queue resolves instantly without re-decoding bitmaps.
 */
internal object ArtworkPaletteCache {
    private val cache = object : LinkedHashMap<String, ArtworkPaletteColors>(
        PALETTE_CACHE_MAX_ENTRIES,
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, ArtworkPaletteColors>?,
        ): Boolean = size > PALETTE_CACHE_MAX_ENTRIES
    }

    @Synchronized
    fun get(key: String): ArtworkPaletteColors? = cache[key]

    @Synchronized
    fun put(key: String, value: ArtworkPaletteColors) {
        cache[key] = value
    }
}

/**
 * Extracts contrast-safe dark background, ambient top glow, and vivid accent colors from [artworkUrl]
 * using Coil + Palette, retaining the last resolved palette while loading (never flashing black)
 * and falling back to a deterministic title-derived tint when a track has no artwork.
 */
@Composable
fun rememberAnimatedArtworkPalette(
    artworkUrl: String?,
    fallbackAccent: Color,
    title: String = "",
): ArtworkPaletteColors {
    val context = LocalContext.current
    val initialFallback = remember(title, fallbackAccent) {
        if (title.isNotBlank()) {
            deterministicTitlePalette(title = title, fallbackAccent = fallbackAccent)
        } else {
            ArtworkPaletteColors(
                backgroundTint = MoodColors.Background,
                accent = fallbackAccent,
                glowTint = MoodColors.SurfaceVariant,
            )
        }
    }

    var resolvedPalette by remember { mutableStateOf(initialFallback) }

    LaunchedEffect(artworkUrl, title, fallbackAccent) {
        val cleanUrl = artworkUrl?.trim().orEmpty()
        if (cleanUrl.isEmpty()) {
            resolvedPalette = if (title.isNotBlank()) {
                deterministicTitlePalette(title = title, fallbackAccent = fallbackAccent)
            } else {
                ArtworkPaletteColors(
                    backgroundTint = MoodColors.Background,
                    accent = fallbackAccent,
                    glowTint = MoodColors.SurfaceVariant,
                )
            }
            return@LaunchedEffect
        }

        ArtworkPaletteCache.get(cleanUrl)?.let { cached ->
            resolvedPalette = cached
            return@LaunchedEffect
        }

        val extracted = extractArtworkPalette(
            context = context,
            artworkUrl = cleanUrl,
            fallbackAccent = fallbackAccent,
        )
        if (extracted != null) {
            ArtworkPaletteCache.put(cleanUrl, extracted)
            resolvedPalette = extracted
        } else if (title.isNotBlank()) {
            resolvedPalette = deterministicTitlePalette(title = title, fallbackAccent = fallbackAccent)
        }
    }

    val animatedBackground by animateColorAsState(
        targetValue = resolvedPalette.backgroundTint,
        animationSpec = tween(durationMillis = 480),
        label = "ArtworkBackgroundTint",
    )
    val animatedGlow by animateColorAsState(
        targetValue = resolvedPalette.glowTint,
        animationSpec = tween(durationMillis = 520),
        label = "ArtworkGlowTint",
    )
    val animatedAccent by animateColorAsState(
        targetValue = resolvedPalette.accent,
        animationSpec = tween(durationMillis = 450),
        label = "ArtworkAccentColor",
    )

    return ArtworkPaletteColors(
        backgroundTint = animatedBackground,
        accent = animatedAccent,
        glowTint = animatedGlow,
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
        darkenForImmersiveBackground(Color(dominantArgb))
    } else {
        MoodColors.Background
    }

    val accentArgb = getVibrantColor(SWATCH_NONE).takeIf { it != SWATCH_NONE }
        ?: getLightVibrantColor(SWATCH_NONE).takeIf { it != SWATCH_NONE }
        ?: getDarkVibrantColor(SWATCH_NONE).takeIf { it != SWATCH_NONE }
        ?: getMutedColor(SWATCH_NONE).takeIf { it != SWATCH_NONE }

    val accent = if (accentArgb != null) {
        brightenForDarkForeground(Color(accentArgb))
    } else {
        fallbackAccent
    }

    val glowArgb = getDarkVibrantColor(SWATCH_NONE).takeIf { it != SWATCH_NONE }
        ?: getVibrantColor(SWATCH_NONE).takeIf { it != SWATCH_NONE }
        ?: dominantArgb
    val glowTint = if (glowArgb != null) {
        val baseGlow = Color(glowArgb)
        val lum = perceivedLuminance(baseGlow)
        lerp(baseGlow, MoodColors.Background, (0.28f + 0.42f * lum).coerceIn(0f, 1f))
    } else {
        backgroundTint
    }

    return ArtworkPaletteColors(
        backgroundTint = backgroundTint,
        accent = accent,
        glowTint = glowTint,
    )
}

/**
 * Deterministic title-hash palette for coverless / local device tracks so every song keeps
 * a cohesive dark-safe ambient backdrop matching its placeholder artwork tile.
 */
internal fun deterministicTitlePalette(
    title: String,
    fallbackAccent: Color = MoodColors.DefaultAccent,
): ArtworkPaletteColors {
    val normalized = title.trim().lowercase()
    if (normalized.isEmpty()) {
        return ArtworkPaletteColors(
            backgroundTint = MoodColors.Background,
            accent = fallbackAccent,
            glowTint = MoodColors.SurfaceVariant,
        )
    }
    var hash = 2166136261L
    for (ch in normalized) {
        hash = (hash xor ch.code.toLong()) * 16777619L
    }
    val hue = (abs(hash % 360L)).toFloat()
    val baseColor = hslToColor(hue = hue, saturation = 0.52f, lightness = 0.46f)
    val accentColor = hslToColor(hue = (hue + 14f) % 360f, saturation = 0.72f, lightness = 0.62f)
    val backgroundTint = darkenForImmersiveBackground(baseColor)
    val glowTint = lerp(baseColor, MoodColors.Background, 0.45f)
    return ArtworkPaletteColors(
        backgroundTint = backgroundTint,
        accent = brightenForDarkForeground(accentColor),
        glowTint = glowTint,
    )
}

internal fun darkenForImmersiveBackground(base: Color): Color {
    val luminance = perceivedLuminance(base)
    // Floor + luminance slope guarantees readable white typography on both bright and dark covers.
    return lerp(base, MoodColors.Background, (0.42f + 0.43f * luminance).coerceIn(0f, 1f))
}

internal fun brightenForDarkForeground(candidate: Color): Color {
    val luminance = perceivedLuminance(candidate)
    return if (luminance < 0.28f) lerp(candidate, Color.White, 0.35f) else candidate
}

internal fun perceivedLuminance(color: Color): Float =
    (0.299f * color.red + 0.587f * color.green + 0.114f * color.blue).coerceIn(0f, 1f)

private fun hslToColor(hue: Float, saturation: Float, lightness: Float): Color {
    val c = (1f - abs(2f * lightness - 1f)) * saturation
    val x = c * (1f - abs(((hue / 60f) % 2f) - 1f))
    val m = lightness - c / 2f
    val (r1, g1, b1) = when {
        hue < 60f -> Triple(c, x, 0f)
        hue < 120f -> Triple(x, c, 0f)
        hue < 180f -> Triple(0f, c, x)
        hue < 240f -> Triple(0f, x, c)
        hue < 300f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    return Color(
        red = (r1 + m).coerceIn(0f, 1f),
        green = (g1 + m).coerceIn(0f, 1f),
        blue = (b1 + m).coerceIn(0f, 1f),
        alpha = 1f,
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

/**
 * Smoothstep radial ambient glow whose transparent tail preserves the glow RGB (never `Color.Transparent`)
 * to prevent dark muddy rings across dark backdrops.
 */
fun smoothRadialGlowBrush(
    glowColor: Color,
    center: Offset,
    radius: Float,
    maxAlpha: Float = 0.42f,
    steps: Int = 16,
): Brush {
    val safeSteps = steps.coerceAtLeast(2)
    val startColor = glowColor.copy(alpha = maxAlpha.coerceIn(0f, 1f))
    val endColor = glowColor.copy(alpha = 0f)
    return Brush.radialGradient(
        colorStops = Array(safeSteps + 1) { index ->
            val t = index / safeSteps.toFloat()
            val eased = t * t * (3f - 2f * t)
            t to lerp(startColor, endColor, eased)
        },
        center = center,
        radius = radius.coerceAtLeast(1f),
    )
}
