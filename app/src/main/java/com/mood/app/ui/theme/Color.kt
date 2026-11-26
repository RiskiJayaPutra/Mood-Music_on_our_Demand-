package com.mood.app.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import com.mood.app.domain.model.MoodCategory

/** Dark-first color tokens for the MOOD design system. */
object MoodColors {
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
