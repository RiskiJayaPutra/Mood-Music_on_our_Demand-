package com.mood.app.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import com.mood.app.domain.model.MoodCategory

/** Color tokens for the MOOD design system across DARK, AMOLED, and LIGHT themes. */
object MoodColors {
    // Standard MOOD Dark
    val Background = Color(0xFF0D0F14)
    val ElevatedSurface = Color(0xFF171A21)
    val SurfaceVariant = Color(0xFF212631)
    val DefaultAccent = Color(0xFF1DB954)
    val OnAccent = Color(0xFF06130B)
    val TextPrimary = Color(0xFFF3F5F8)
    val TextSecondary = Color(0xFFA2AAB8)
    val OutlineSubtle = Color(0xFF2D3340)
    val Error = Color(0xFFCF6679)
    val OnError = Color(0xFF1B070B)
    val LikedHeart = Color(0xFFFF4D6D)
    val ShimmerBase = Color(0xFF1C2029)
    val ShimmerHighlight = Color(0xFF2A303D)

    // True OLED AMOLED Black
    val AmoledBackground = Color(0xFF000000)
    val AmoledElevatedSurface = Color(0xFF0B0C10)
    val AmoledSurfaceVariant = Color(0xFF151820)
    val AmoledOutlineSubtle = Color(0xFF232732)
    val AmoledShimmerBase = Color(0xFF111318)
    val AmoledShimmerHighlight = Color(0xFF1E222B)

    // High-contrast Light theme
    val LightBackground = Color(0xFFF6F7FA)
    val LightElevatedSurface = Color(0xFFFFFFFF)
    val LightSurfaceVariant = Color(0xFFE9EDF5)
    val LightTextPrimary = Color(0xFF0F141E)
    val LightTextSecondary = Color(0xFF525D70)
    val LightOutlineSubtle = Color(0xFFD0D7E3)
    val LightError = Color(0xFFB3261E)
    val LightOnError = Color(0xFFFFFFFF)
    val LightShimmerBase = Color(0xFFE2E6EF)
    val LightShimmerHighlight = Color(0xFFF3F5FA)
}

/** Semantic tokens outside standard Material 3 color roles. */
@Immutable
data class MoodSemanticColors(
    val likedHeart: Color = MoodColors.LikedHeart,
    val shimmerBase: Color = MoodColors.ShimmerBase,
    val shimmerHighlight: Color = MoodColors.ShimmerHighlight,
    val elevatedCard: Color = MoodColors.ElevatedSurface,
)

/** Maps each [MoodCategory] to a curated high-contrast accent color on dark surfaces. */
fun MoodCategory.accentColor(): Color = when (this) {
    MoodCategory.CHILL -> Color(0xFF1DB954)
    MoodCategory.FOCUS -> Color(0xFF38BDF8)
    MoodCategory.HAPPY -> Color(0xFFFBBF24)
    MoodCategory.SAD -> Color(0xFF818CF8)
    MoodCategory.ENERGETIC -> Color(0xFFFB7185)
    MoodCategory.ROMANTIC -> Color(0xFFF472B6)
}
