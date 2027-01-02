package com.mood.app.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.mood.app.domain.model.MoodCategory
import kotlin.math.max
import kotlin.math.min

/** Color tokens for the MOOD design system across DARK, AMOLED, and LIGHT themes. */
object MoodColors {
    // Standard MOOD Dark
    val Background = Color(0xFF0D0F14)
    val ElevatedSurface = Color(0xFF171A21)
    val SurfaceVariant = Color(0xFF212631)
    val DarkSurfaceContainerLowest = Color(0xFF090B0F)
    val DarkSurfaceContainerLow = Color(0xFF12151C)
    val DarkSurfaceContainer = Color(0xFF171A21)
    val DarkSurfaceContainerHigh = Color(0xFF1E222B)
    val DarkSurfaceContainerHighest = Color(0xFF262B37)
    // MOOD signature electric seafoam accent (Wave P3 brand identity refresh, GATE-2 = B)
    val DefaultAccent = Color(0xFF22C997)
    val OnAccent = Color(0xFF04140F)
    val TextPrimary = Color(0xFFF3F5F8)
    val TextSecondary = Color(0xFFA2AAB8)
    val OutlineSubtle = Color(0xFF2D3340)
    val OutlineControlDark = Color(0xFF5A6478)
    val OutlineVariantDark = Color(0xFF252B37)
    val Error = Color(0xFFCF6679)
    val OnError = Color(0xFF1B070B)
    val DarkErrorContainer = Color(0xFF3B151D)
    val DarkErrorOnContainer = Color(0xFFFFD9DE)
    val AuthErrorTextDark = Color(0xFFFFB4C0)
    val LikedHeart = Color(0xFFFF4D6D)
    val ShimmerBase = Color(0xFF1C2029)
    val ShimmerHighlight = Color(0xFF2A303D)

    // True OLED AMOLED Black
    val AmoledBackground = Color(0xFF000000)
    val AmoledElevatedSurface = Color(0xFF0B0C10)
    val AmoledSurfaceVariant = Color(0xFF151820)
    val AmoledSurfaceContainerLowest = Color(0xFF000000)
    val AmoledSurfaceContainerLow = Color(0xFF07080B)
    val AmoledSurfaceContainer = Color(0xFF0B0C10)
    val AmoledSurfaceContainerHigh = Color(0xFF12141B)
    val AmoledSurfaceContainerHighest = Color(0xFF1A1E28)
    val AmoledOutlineSubtle = Color(0xFF232732)
    val OutlineControlAmoled = Color(0xFF525B6E)
    val OutlineVariantAmoled = Color(0xFF1D212B)
    val AmoledErrorContainer = Color(0xFF341018)
    val AmoledShimmerBase = Color(0xFF111318)
    val AmoledShimmerHighlight = Color(0xFF1E222B)

    // High-contrast Light theme
    val LightBackground = Color(0xFFF6F7FA)
    val LightElevatedSurface = Color(0xFFFFFFFF)
    val LightSurfaceVariant = Color(0xFFE9EDF5)
    val LightSurfaceContainerLowest = Color(0xFFFFFFFF)
    val LightSurfaceContainerLow = Color(0xFFF6F7FA)
    val LightSurfaceContainer = Color(0xFFF0F2F7)
    val LightSurfaceContainerHigh = Color(0xFFE9EDF5)
    val LightSurfaceContainerHighest = Color(0xFFE0E5F0)
    val LightTextPrimary = Color(0xFF0F141E)
    val LightTextSecondary = Color(0xFF525D70)
    val LightOutlineSubtle = Color(0xFFD0D7E3)
    val OutlineControlLight = Color(0xFF7E8A9E)
    val OutlineVariantLight = Color(0xFFDCE2EC)
    val LightError = Color(0xFFB3261E)
    val LightOnError = Color(0xFFFFFFFF)
    val LightErrorContainer = Color(0xFFFDE8E8)
    val LightErrorOnContainer = Color(0xFF7F1D1D)
    val LightShimmerBase = Color(0xFFE2E6EF)
    val LightShimmerHighlight = Color(0xFFF3F5FA)

    // Semantic status tokens (Dark/AMOLED)
    val SuccessDark = Color(0xFF4ADE80)
    val SuccessContainerDark = Color(0xFF102A1B)
    val OnSuccessContainerDark = Color(0xFFBBF7D0)
    val WarningDark = Color(0xFFFBBF24)
    val WarningContainerDark = Color(0xFF2D220A)
    val OnWarningContainerDark = Color(0xFFFEF08A)
    val InfoDark = Color(0xFF38BDF8)
    val InfoContainerDark = Color(0xFF0C2334)
    val OnInfoContainerDark = Color(0xFFBAE6FD)

    // Semantic status tokens (Light - WCAG AA >= 4.5:1)
    val SuccessLight = Color(0xFF15803D)
    val SuccessContainerLight = Color(0xFFDCFCE7)
    val OnSuccessContainerLight = Color(0xFF14532D)
    val WarningLight = Color(0xFFB45309)
    val WarningContainerLight = Color(0xFFFEF3C7)
    val OnWarningContainerLight = Color(0xFF78350F)
    val InfoLight = Color(0xFF0369A1)
    val InfoContainerLight = Color(0xFFE0F2FE)
    val OnInfoContainerLight = Color(0xFF0C4A6E)

    // Curated WCAG AA (>= 4.5:1 vs both #FFFFFF and #F6F7FA) Light-mode mood primaries
    val LightMoodChill = Color(0xFF0B7A5C)
    val LightMoodFocus = Color(0xFF0369A1)
    val LightMoodHappy = Color(0xFF946200)
    val LightMoodSad = Color(0xFF4F46E5)
    val LightMoodEnergetic = Color(0xFFBE123C)
    val LightMoodRomantic = Color(0xFFBE185D)
}

/** Semantic tokens outside standard Material 3 color roles. */
@Immutable
data class MoodSemanticColors(
    val likedHeart: Color = MoodColors.LikedHeart,
    val shimmerBase: Color = MoodColors.ShimmerBase,
    val shimmerHighlight: Color = MoodColors.ShimmerHighlight,
    val elevatedCard: Color = MoodColors.ElevatedSurface,
    val success: Color = MoodColors.SuccessDark,
    val successContainer: Color = MoodColors.SuccessContainerDark,
    val onSuccessContainer: Color = MoodColors.OnSuccessContainerDark,
    val warning: Color = MoodColors.WarningDark,
    val warningContainer: Color = MoodColors.WarningContainerDark,
    val onWarningContainer: Color = MoodColors.OnWarningContainerDark,
    val info: Color = MoodColors.InfoDark,
    val infoContainer: Color = MoodColors.InfoContainerDark,
    val onInfoContainer: Color = MoodColors.OnInfoContainerDark,
)

/**
 * Picks high-contrast foreground ink for [this] background using WCAG 2.1 relative luminance
 * (`sqrt(1.05 * 0.05) - 0.05 ≈ 0.179`).
 */
fun Color.bestContrastInk(
    dark: Color = MoodColors.OnAccent,
    light: Color = Color.White,
): Color = if (luminance() > 0.179f) dark else light

/** Computes the WCAG 2.1 contrast ratio between [this] and [other]. */
internal fun Color.contrastRatioWith(other: Color): Float {
    val l1 = luminance()
    val l2 = other.luminance()
    return (max(l1, l2) + 0.05f) / (min(l1, l2) + 0.05f)
}

/** Maps each [MoodCategory] to a curated high-contrast accent color on dark surfaces. */
fun MoodCategory.accentColor(): Color = accentColor(isLight = false)

/**
 * Maps each [MoodCategory] to a curated high-contrast accent color for either dark surfaces
 * (`isLight = false`) or WCAG AA light surfaces (`isLight = true`, >= 4.5:1 vs `#FFFFFF` & `#F6F7FA`).
 */
fun MoodCategory.accentColor(isLight: Boolean = false): Color = if (isLight) {
    when (this) {
        MoodCategory.CHILL -> MoodColors.LightMoodChill
        MoodCategory.FOCUS -> MoodColors.LightMoodFocus
        MoodCategory.HAPPY -> MoodColors.LightMoodHappy
        MoodCategory.SAD -> MoodColors.LightMoodSad
        MoodCategory.ENERGETIC -> MoodColors.LightMoodEnergetic
        MoodCategory.ROMANTIC -> MoodColors.LightMoodRomantic
    }
} else {
    when (this) {
        MoodCategory.CHILL -> Color(0xFF22C997)
        MoodCategory.FOCUS -> Color(0xFF38BDF8)
        MoodCategory.HAPPY -> Color(0xFFFBBF24)
        MoodCategory.SAD -> Color(0xFF818CF8)
        MoodCategory.ENERGETIC -> Color(0xFFFB7185)
        MoodCategory.ROMANTIC -> Color(0xFFF472B6)
    }
}
