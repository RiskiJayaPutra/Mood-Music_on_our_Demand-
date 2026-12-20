package com.mood.app.ui.components

import android.graphics.Color as AndroidColor
import android.graphics.RectF
import com.mood.app.domain.recommendation.TimeOfDayBucket
import com.mood.app.ui.components.share.ShareCardAspectRatio
import com.mood.app.ui.components.share.ShareCardThemePreset
import java.util.Locale
import kotlin.math.pow
import kotlin.math.roundToInt

internal data class CardPalette(
    val bgTop: Int,
    val bgMid: Int,
    val bgBottom: Int,
    val accent: Int,
    val secondaryGlow: Int,
    val surfaceFill: Int,
    val surfaceStroke: Int,
    val primaryInk: Int,
    val secondaryInk: Int,
    val tertiaryInk: Int,
    val dividerInk: Int,
    val isDarkBackground: Boolean,
    val useSerifHeadline: Boolean,
    val showGrain: Boolean,
    val grainAlpha: Int,
)

internal data class SafeMetrics(
    val top: Float,
    val bottom: Float,
    val side: Float,
)

/**
 * Resolves theme palettes, WCAG 4.5:1 ink contrast, smoothstep gradient stops, and aspect-ratio
 * safe zones for [ShareCardRenderer].
 */
internal object ArtworkPaletteSampler {
    const val COLOR_OBSIDIAN = 0xFF0A0C11.toInt()
    const val COLOR_EDITORIAL_BG = 0xFF111110.toInt()
    const val COLOR_VINYL_BG = 0xFF0C0E13.toInt()
    const val COLOR_OLED_BLACK = 0xFF000000.toInt()
    const val COLOR_INK_LIGHT = 0xFFF6F7FA.toInt()
    const val COLOR_INK_DARK = 0xFF101218.toInt()
    const val DEFAULT_ACCENT = 0xFF1DB954.toInt()

    fun resolvePalette(preset: ShareCardThemePreset, rawAccent: Int): CardPalette {
        val accent = normalizeAccent(rawAccent)
        return when (preset) {
            ShareCardThemePreset.AURA_GLASS -> CardPalette(
                bgTop = blendColors(COLOR_OBSIDIAN, accent, 0.34f),
                bgMid = blendColors(COLOR_OBSIDIAN, accent, 0.16f),
                bgBottom = COLOR_OBSIDIAN,
                accent = accent,
                secondaryGlow = shiftHue(accent, 42f),
                surfaceFill = 0x18FFFFFF,
                surfaceStroke = 0x2BFFFFFF,
                primaryInk = COLOR_INK_LIGHT,
                secondaryInk = withAlpha(COLOR_INK_LIGHT, 198),
                tertiaryInk = withAlpha(COLOR_INK_LIGHT, 140),
                dividerInk = 0x24FFFFFF,
                isDarkBackground = true,
                useSerifHeadline = false,
                showGrain = true,
                grainAlpha = 10,
            )
            ShareCardThemePreset.EDITORIAL -> CardPalette(
                bgTop = 0xFF171614.toInt(),
                bgMid = COLOR_EDITORIAL_BG,
                bgBottom = 0xFF0A0A09.toInt(),
                accent = accent,
                secondaryGlow = accent,
                surfaceFill = 0x10FFFFFF,
                surfaceStroke = 0x26FFFFFF,
                primaryInk = 0xFFF5F1E8.toInt(),
                secondaryInk = withAlpha(0xFFF5F1E8.toInt(), 188),
                tertiaryInk = withAlpha(0xFFF5F1E8.toInt(), 132),
                dividerInk = 0x2EFFFFFF,
                isDarkBackground = true,
                useSerifHeadline = true,
                showGrain = true,
                grainAlpha = 12,
            )
            ShareCardThemePreset.VINYL -> CardPalette(
                bgTop = blendColors(COLOR_VINYL_BG, accent, 0.24f),
                bgMid = COLOR_VINYL_BG,
                bgBottom = 0xFF07080B.toInt(),
                accent = accent,
                secondaryGlow = shiftHue(accent, -34f),
                surfaceFill = 0x15FFFFFF,
                surfaceStroke = 0x28FFFFFF,
                primaryInk = COLOR_INK_LIGHT,
                secondaryInk = withAlpha(COLOR_INK_LIGHT, 194),
                tertiaryInk = withAlpha(COLOR_INK_LIGHT, 138),
                dividerInk = 0x24FFFFFF,
                isDarkBackground = true,
                useSerifHeadline = false,
                showGrain = true,
                grainAlpha = 10,
            )
            ShareCardThemePreset.CHROMA_BLOCK -> {
                val chromaBase = clampChromaBlockColor(accent)
                val chromaTop = blendColors(chromaBase, AndroidColor.WHITE, 0.08f)
                val chromaBottom = blendColors(chromaBase, AndroidColor.BLACK, 0.24f)
                // WCAG 2.1 relative-luminance contrast solver against mid/base tone
                val lightContrast = wcagContrastRatio(COLOR_INK_LIGHT, chromaBase)
                val darkContrast = wcagContrastRatio(COLOR_INK_DARK, chromaBase)
                val useDarkInk = darkContrast >= lightContrast && darkContrast >= 4.5
                val primaryInk = if (useDarkInk) COLOR_INK_DARK else COLOR_INK_LIGHT
                val surfaceFill = if (useDarkInk) 0x18000000 else 0x20FFFFFF
                val surfaceStroke = if (useDarkInk) 0x26000000 else 0x33FFFFFF
                CardPalette(
                    bgTop = chromaTop,
                    bgMid = chromaBase,
                    bgBottom = chromaBottom,
                    accent = primaryInk,
                    secondaryGlow = chromaTop,
                    surfaceFill = surfaceFill,
                    surfaceStroke = surfaceStroke,
                    primaryInk = primaryInk,
                    secondaryInk = withAlpha(primaryInk, 206),
                    tertiaryInk = withAlpha(primaryInk, 156),
                    dividerInk = withAlpha(primaryInk, 48),
                    isDarkBackground = !useDarkInk,
                    useSerifHeadline = false,
                    showGrain = true,
                    grainAlpha = 8,
                )
            }
            ShareCardThemePreset.MIDNIGHT_MINIMAL -> CardPalette(
                bgTop = COLOR_OLED_BLACK,
                bgMid = COLOR_OLED_BLACK,
                bgBottom = COLOR_OLED_BLACK,
                accent = accent,
                secondaryGlow = accent,
                surfaceFill = 0x0CFFFFFF,
                surfaceStroke = 0x22FFFFFF,
                primaryInk = COLOR_INK_LIGHT,
                secondaryInk = withAlpha(COLOR_INK_LIGHT, 184),
                tertiaryInk = withAlpha(COLOR_INK_LIGHT, 126),
                dividerInk = 0x22FFFFFF,
                isDarkBackground = true,
                useSerifHeadline = false,
                showGrain = false,
                grainAlpha = 0,
            )
        }
    }

    fun safeMetricsFor(aspectRatio: ShareCardAspectRatio): SafeMetrics = when (aspectRatio) {
        ShareCardAspectRatio.STORY_9_16 -> SafeMetrics(top = 180f, bottom = 210f, side = 76f)
        ShareCardAspectRatio.FEED_4_5 -> SafeMetrics(top = 76f, bottom = 76f, side = 76f)
        ShareCardAspectRatio.SQUARE_1_1 -> SafeMetrics(top = 60f, bottom = 60f, side = 64f)
    }


    fun buildSmoothstepStops(top: Int, mid: Int, bottom: Int, steps: Int): IntArray {
        return IntArray(steps) { i ->
            val rawT = i / (steps - 1f)
            val smoothT = rawT * rawT * (3f - 2f * rawT)
            if (smoothT < 0.5f) {
                blendColors(top, mid, smoothT * 2f)
            } else {
                blendColors(mid, bottom, (smoothT - 0.5f) * 2f)
            }
        }
    }

    fun buildAlphaSmoothstepStops(rgbColor: Int, startAlpha: Int, endAlpha: Int, steps: Int): IntArray {
        val r = AndroidColor.red(rgbColor)
        val g = AndroidColor.green(rgbColor)
        val b = AndroidColor.blue(rgbColor)
        return IntArray(steps) { i ->
            val rawT = i / (steps - 1f)
            val smoothT = rawT * rawT * (3f - 2f * rawT)
            val a = (startAlpha + (endAlpha - startAlpha) * smoothT).roundToInt().coerceIn(0, 255)
            AndroidColor.argb(a, r, g, b)
        }
    }

    fun normalizeAccent(color: Int): Int {
        val hsv = FloatArray(3)
        AndroidColor.colorToHSV(color, hsv)
        if (hsv[1] < 0.12f || hsv[2] < 0.25f) return DEFAULT_ACCENT
        hsv[1] = hsv[1].coerceIn(0.45f, 0.90f)
        hsv[2] = hsv[2].coerceIn(0.55f, 0.92f)
        return AndroidColor.HSVToColor(hsv)
    }

    fun clampChromaBlockColor(color: Int): Int {
        val hsv = FloatArray(3)
        AndroidColor.colorToHSV(color, hsv)
        hsv[1] = hsv[1].coerceIn(0.48f, 0.80f)
        hsv[2] = hsv[2].coerceIn(0.32f, 0.70f)
        return AndroidColor.HSVToColor(hsv)
    }

    fun shiftHue(color: Int, degrees: Float): Int {
        val hsv = FloatArray(3)
        AndroidColor.colorToHSV(color, hsv)
        hsv[0] = (hsv[0] + degrees + 360f) % 360f
        return AndroidColor.HSVToColor(hsv)
    }

    fun wcagContrastRatio(fg: Int, bg: Int): Double {
        val l1 = relativeLuminance(fg)
        val l2 = relativeLuminance(bg)
        val lighter = maxOf(l1, l2)
        val darker = minOf(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    fun relativeLuminance(color: Int): Double {
        fun linear(channel: Int): Double {
            val srgb = channel / 255.0
            return if (srgb <= 0.03928) srgb / 12.92 else ((srgb + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linear(AndroidColor.red(color)) +
            0.7152 * linear(AndroidColor.green(color)) +
            0.0722 * linear(AndroidColor.blue(color))
    }

    fun bucketColor(bucket: TimeOfDayBucket, accent: Int, preset: ShareCardThemePreset): Int {
        if (preset == ShareCardThemePreset.CHROMA_BLOCK) {
            return when (bucket) {
                TimeOfDayBucket.MORNING -> withAlpha(accent, 235)
                TimeOfDayBucket.AFTERNOON -> withAlpha(accent, 185)
                TimeOfDayBucket.EVENING -> withAlpha(accent, 140)
                TimeOfDayBucket.LATE_NIGHT -> withAlpha(accent, 96)
            }
        }
        return when (bucket) {
            TimeOfDayBucket.MORNING -> 0xFFF5B749.toInt()
            TimeOfDayBucket.AFTERNOON -> 0xFF38BDF8.toInt()
            TimeOfDayBucket.EVENING -> 0xFFF97316.toInt()
            TimeOfDayBucket.LATE_NIGHT -> 0xFFA78BFA.toInt()
        }
    }

    fun TimeOfDayBucket.shortLabel(): String = when (this) {
        TimeOfDayBucket.MORNING -> "Pagi"
        TimeOfDayBucket.AFTERNOON -> "Siang"
        TimeOfDayBucket.EVENING -> "Sore"
        TimeOfDayBucket.LATE_NIGHT -> "Malam"
    }

    fun formatDurationMs(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val min = totalSec / 60L
        val sec = totalSec % 60L
        return String.format(Locale.US, "%d:%02d", min, sec)
    }

    fun RectF.snap(): RectF = RectF(
        left.roundToInt().toFloat(),
        top.roundToInt().toFloat(),
        right.roundToInt().toFloat(),
        bottom.roundToInt().toFloat(),
    )

    fun withAlpha(color: Int, alpha: Int): Int =
        AndroidColor.argb(
            alpha.coerceIn(0, 255),
            AndroidColor.red(color),
            AndroidColor.green(color),
            AndroidColor.blue(color),
        )

    fun blendColors(from: Int, to: Int, ratio: Float): Int {
        val t = ratio.coerceIn(0f, 1f)
        val r = (AndroidColor.red(from) * (1f - t) + AndroidColor.red(to) * t).roundToInt()
        val g = (AndroidColor.green(from) * (1f - t) + AndroidColor.green(to) * t).roundToInt()
        val b = (AndroidColor.blue(from) * (1f - t) + AndroidColor.blue(to) * t).roundToInt()
        return AndroidColor.rgb(r, g, b)
    }

    fun toHexRgb(color: Int): String = String.format(
        Locale.US,
        "#%02X%02X%02X",
        AndroidColor.red(color),
        AndroidColor.green(color),
        AndroidColor.blue(color),
    )
}