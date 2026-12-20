package com.mood.app.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import com.mood.app.domain.model.Track
import com.mood.app.ui.components.ArtworkPaletteSampler.snap
import com.mood.app.ui.components.ArtworkPaletteSampler.withAlpha
import com.mood.app.ui.components.VinylCardPainter.drawVinylDisc
import com.mood.app.ui.components.share.ShareCardAspectRatio
import com.mood.app.ui.components.share.ShareCardThemePreset
import kotlin.math.roundToInt

/**
 * Multi-line optical lyric share card painter extracted from [ShareCardRenderer].
 */
internal object LyricCardPainter {
    fun ShareCardRenderer.drawMultiLineLyricLayout(
        canvas: Canvas,
        w: Float,
        h: Float,
        safe: SafeMetrics,
        track: Track,
        lyricLines: List<String>,
        palette: CardPalette,
        preset: ShareCardThemePreset,
        aspectRatio: ShareCardAspectRatio,
        artworkBitmap: Bitmap?,
        brandLogoBitmap: Bitmap?,
    ) {
        val contentLeft = safe.side
        val contentRight = w - safe.side
        val isSquare = aspectRatio == ShareCardAspectRatio.SQUARE_1_1

        // 1. Editorial Track Header Row (full circular vinyl on VINYL, bold square cover otherwise)
        val headerTop = safe.top
        val artSize = if (isSquare) 128f else 148f
        val artRadius = if (isSquare) 22f else 26f
        val artRect = RectF(contentLeft, headerTop, contentLeft + artSize, headerTop + artSize).snap()
        if (preset == ShareCardThemePreset.VINYL) {
            drawVinylDisc(
                canvas = canvas,
                centerX = contentLeft + artSize / 2f,
                centerY = headerTop + artSize / 2f,
                radius = artSize / 2f,
                labelColor = palette.accent,
                artworkBitmap = artworkBitmap,
            )
        } else {
            drawRoundedArtwork(
                canvas = canvas,
                rect = artRect,
                radius = artRadius,
                artworkBitmap = artworkBitmap,
                accentColorArgb = palette.accent,
                borderColor = palette.surfaceStroke,
                drawShadow = true,
            )
        }

        val metaGap = if (isSquare) 28f else 32f
        val metaLeft = artRect.right + metaGap
        val metaWidth = (contentRight - metaLeft).toInt().coerceAtLeast(160)
        val headerTitlePaint = crispTextPaint(
            color = palette.primaryInk,
            size = if (isSquare) 44f else 48f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
            letterSpacing = -0.015f,
        )
        val headerArtistPaint = crispTextPaint(
            color = palette.secondaryInk,
            size = if (isSquare) 32f else 34f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL),
        )
        val titleArtistGap = if (isSquare) 6f else 8f
        val titleLayout = buildStaticLayout(track.title, headerTitlePaint, metaWidth, maxLines = 2, lineMult = 1.08f)
        val artistLayout = buildStaticLayout(track.artistName, headerArtistPaint, metaWidth, maxLines = 1, lineMult = 1.05f)
        val metaTotalH = titleLayout.height + titleArtistGap + artistLayout.height
        val metaTop = (artRect.centerY() - metaTotalH / 2f).coerceAtLeast(artRect.top)
        drawLayout(canvas, titleLayout, metaLeft, metaTop)
        drawLayout(canvas, artistLayout, metaLeft, metaTop + titleLayout.height + titleArtistGap)
        val headerBottom = maxOf(artRect.bottom, metaTop + metaTotalH)

        // Subtle divider rule on EDITORIAL and MIDNIGHT_MINIMAL
        val dividerY = headerBottom + if (isSquare) 26f else 38f
        if (preset == ShareCardThemePreset.EDITORIAL || preset == ShareCardThemePreset.MIDNIGHT_MINIMAL) {
            val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = palette.dividerInk
                strokeWidth = 2f
            }
            canvas.drawLine(contentLeft, dividerY, contentRight, dividerY, linePaint)
        }

        // 2. Hero Multi-Line Lyric Stage (Open Typography — NO stiff box-in-box!)
        val footerHeight = 76f
        val footerTop = h - safe.bottom - footerHeight
        val stageTop = dividerY + if (isSquare) 24f else 36f
        val stageBottom = footerTop - 32f
        val stageHeight = (stageBottom - stageTop).coerceAtLeast(240f)

        val hasAccentRail = preset == ShareCardThemePreset.AURA_GLASS ||
            preset == ShareCardThemePreset.VINYL ||
            preset == ShareCardThemePreset.MIDNIGHT_MINIMAL
        val textLeft = if (hasAccentRail) contentLeft + 34f else contentLeft
        val textWidth = (contentRight - textLeft).toInt().coerceAtLeast(220)

        // Smart Auto-Fill Optical Typography Engine:
        // Search down from an ambitious editorial ceiling to find the largest crisp font size
        // whose combined multi-line block fills ~80% of the stage with clean breathing margins.
        val maxFont = when {
            lyricLines.size <= 2 -> if (isSquare) 92f else 108f
            lyricLines.size == 3 -> if (isSquare) 80f else 92f
            else -> if (isSquare) 70f else 82f
        }
        val minFont = 44f
        val emergencyMinFont = 32f
        var fontSize = maxFont

        val quoteTypeface = if (palette.useSerifHeadline) {
            Typeface.create(Typeface.SERIF, Typeface.BOLD)
        } else {
            Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }

        val quoteGlyphSpace = if (preset == ShareCardThemePreset.EDITORIAL || preset == ShareCardThemePreset.CHROMA_BLOCK) 58f else 0f
        val usableStageH = (stageHeight - quoteGlyphSpace).coerceAtLeast(180f)
        val targetFillHeight = (stageHeight * 0.80f - quoteGlyphSpace).coerceAtLeast(180f)

        var measuredLayouts: List<StaticLayout>
        var measuredTotalH: Float
        var measuredLineGap: Float
        while (true) {
            val lineGap = if (lyricLines.size <= 1) 0f else (fontSize * 0.34f).coerceIn(16f, 34f)
            val lyricPaint = crispTextPaint(
                color = palette.primaryInk,
                size = fontSize,
                typeface = quoteTypeface,
                letterSpacing = if (palette.useSerifHeadline) -0.01f else -0.02f,
            )
            val layouts = lyricLines.map { line ->
                buildStaticLayout(
                    text = line,
                    paint = lyricPaint,
                    width = textWidth,
                    maxLines = 6,
                    lineMult = 1.18f,
                    ellipsize = false,
                )
            }
            val combinedH = layouts.sumOf { it.height }.toFloat() + lineGap * (layouts.size - 1).coerceAtLeast(0)
            val fitsTarget = combinedH <= targetFillHeight
            val reachedFloorAndFitsStage = fontSize <= minFont && combinedH <= usableStageH
            if (fitsTarget || reachedFloorAndFitsStage || fontSize <= emergencyMinFont) {
                measuredLayouts = layouts
                measuredTotalH = combinedH
                measuredLineGap = lineGap
                break
            }
            fontSize -= 2f
        }

        val blockTotalH = measuredTotalH + quoteGlyphSpace
        val blockTop = (stageTop + (stageHeight - blockTotalH) * 0.48f).coerceAtLeast(stageTop)

        if (quoteGlyphSpace > 0f) {
            val quoteMarkPaint = crispTextPaint(
                color = if (preset == ShareCardThemePreset.CHROMA_BLOCK) withAlpha(palette.primaryInk, 120) else palette.accent,
                size = 96f,
                typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD),
            )
            canvas.drawText("“", textLeft - 4f, blockTop + 68f, quoteMarkPaint)
        }

        val lyricsStartY = blockTop + quoteGlyphSpace
        if (hasAccentRail) {
            val railPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    contentLeft,
                    lyricsStartY,
                    contentLeft,
                    lyricsStartY + measuredTotalH,
                    palette.accent,
                    withAlpha(palette.accent, 90),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRoundRect(
                RectF(contentLeft, lyricsStartY + 6f, contentLeft + 8f, lyricsStartY + measuredTotalH - 6f).snap(),
                4f,
                4f,
                railPaint,
            )
        }

        var cursorY = lyricsStartY
        measuredLayouts.forEachIndexed { index, layout ->
            drawLayout(canvas, layout, textLeft, cursorY)
            cursorY += layout.height + if (index < measuredLayouts.lastIndex) measuredLineGap else 0f
        }

        // 3. Signature Brand Footer (clean monochrome logo + MOOD, no right-side clutter)
        drawSignatureFooter(
            canvas = canvas,
            left = contentLeft,
            right = contentRight,
            top = footerTop,
            badgeLabel = "",
            palette = palette,
            brandLogoBitmap = brandLogoBitmap,
        )
    }

}