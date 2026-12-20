package com.mood.app.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import com.mood.app.domain.model.Track
import com.mood.app.ui.components.ArtworkPaletteSampler.COLOR_INK_DARK
import com.mood.app.ui.components.ArtworkPaletteSampler.COLOR_INK_LIGHT
import com.mood.app.ui.components.ArtworkPaletteSampler.COLOR_OBSIDIAN
import com.mood.app.ui.components.ArtworkPaletteSampler.blendColors
import com.mood.app.ui.components.ArtworkPaletteSampler.formatDurationMs
import com.mood.app.ui.components.ArtworkPaletteSampler.relativeLuminance
import com.mood.app.ui.components.ArtworkPaletteSampler.snap
import com.mood.app.ui.components.ArtworkPaletteSampler.withAlpha
import com.mood.app.ui.components.share.ShareCardAspectRatio
import com.mood.app.ui.components.share.ShareCardThemePreset
import kotlin.math.roundToInt

/**
 * Track showcase and full circular vinyl disc painter extracted from [ShareCardRenderer].
 */
internal object VinylCardPainter {
    fun ShareCardRenderer.drawTrackShowcaseLayout(
        canvas: Canvas,
        w: Float,
        h: Float,
        safe: SafeMetrics,
        track: Track,
        palette: CardPalette,
        preset: ShareCardThemePreset,
        aspectRatio: ShareCardAspectRatio,
        artworkBitmap: Bitmap?,
        brandLogoBitmap: Bitmap?,
        positionMs: Long,
        durationMs: Long,
        isPlaying: Boolean,
    ) {
        val contentLeft = safe.side
        val contentRight = w - safe.side
        val contentW = contentRight - contentLeft

        // Centered Eyebrow Header
        val eyebrowPaint = crispTextPaint(
            color = palette.secondaryInk,
            size = 24f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
            letterSpacing = 0.16f,
            align = Paint.Align.CENTER,
        )
        val eyebrowY = safe.top + 28f
        val eyebrowText = if (track.releaseYear != null && track.releaseYear in 1900..2100) {
            "SEDANG DIPUTAR · ${track.releaseYear}"
        } else {
            "SEDANG DIPUTAR"
        }
        canvas.drawText(eyebrowText, w / 2f, eyebrowY, eyebrowPaint)

        // Pre-measure showcase block for true optical vertical & horizontal centering
        val isVinyl = preset == ShareCardThemePreset.VINYL
        val artSize = when (aspectRatio) {
            ShareCardAspectRatio.STORY_9_16 -> 680f
            ShareCardAspectRatio.FEED_4_5 -> 530f
            ShareCardAspectRatio.SQUARE_1_1 -> 390f
        }
        val gapToMeta = when (aspectRatio) {
            ShareCardAspectRatio.STORY_9_16 -> 56f
            ShareCardAspectRatio.FEED_4_5 -> 38f
            ShareCardAspectRatio.SQUARE_1_1 -> 24f
        }
        val titleSize = when (aspectRatio) {
            ShareCardAspectRatio.STORY_9_16 -> 58f
            ShareCardAspectRatio.FEED_4_5 -> 52f
            ShareCardAspectRatio.SQUARE_1_1 -> 44f
        }
        val titlePaint = crispTextPaint(
            color = palette.primaryInk,
            size = titleSize,
            typeface = Typeface.create(
                if (palette.useSerifHeadline) Typeface.SERIF else Typeface.SANS_SERIF,
                Typeface.BOLD,
            ),
            letterSpacing = -0.02f,
        )
        val artistPaint = crispTextPaint(
            color = palette.secondaryInk,
            size = if (aspectRatio == ShareCardAspectRatio.SQUARE_1_1) 30f else 36f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL),
        )

        val textWidth = contentW.toInt().coerceAtLeast(220)
        val titleLayout = buildStaticLayout(
            text = track.title,
            paint = titlePaint,
            width = textWidth,
            maxLines = 2,
            lineMult = 1.12f,
            alignment = Layout.Alignment.ALIGN_CENTER,
        )
        val artistSubtitle = formatArtistSubtitle(track)
        val artistLayout = buildStaticLayout(
            text = artistSubtitle,
            paint = artistPaint,
            width = textWidth,
            maxLines = 1,
            lineMult = 1.1f,
            alignment = Layout.Alignment.ALIGN_CENTER,
        )

        val footerHeight = 76f
        val footerTop = h - safe.bottom - footerHeight
        val stageTop = eyebrowY + 24f
        val stageBottom = footerTop - 28f
        val stageH = (stageBottom - stageTop).coerceAtLeast(320f)

        val scrubberGap = when (aspectRatio) {
            ShareCardAspectRatio.STORY_9_16 -> 44f
            ShareCardAspectRatio.FEED_4_5 -> 30f
            ShareCardAspectRatio.SQUARE_1_1 -> 20f
        }
        val scrubberTotalH = 42f
        val transportGap = when (aspectRatio) {
            ShareCardAspectRatio.STORY_9_16 -> 40f
            ShareCardAspectRatio.FEED_4_5 -> 28f
            ShareCardAspectRatio.SQUARE_1_1 -> 18f
        }
        val transportCircleSize = when (aspectRatio) {
            ShareCardAspectRatio.STORY_9_16 -> 98f
            ShareCardAspectRatio.FEED_4_5 -> 84f
            ShareCardAspectRatio.SQUARE_1_1 -> 70f
        }
        val effectiveDurationMs = if (durationMs > 0L) durationMs else track.durationSec * 1000L
        val baseBlockH = artSize + gapToMeta + titleLayout.height + 12f + artistLayout.height
        val showScrubber = effectiveDurationMs > 0L && (baseBlockH + scrubberGap + scrubberTotalH) <= stageH
        val blockWithScrubberH = baseBlockH + if (showScrubber) scrubberGap + scrubberTotalH else 0f
        val showTransportControls = (blockWithScrubberH + transportGap + transportCircleSize) <= stageH
        val totalBlockH = blockWithScrubberH + if (showTransportControls) transportGap + transportCircleSize else 0f
        val blockTop = (stageTop + (stageH - totalBlockH) * 0.48f).coerceAtLeast(stageTop)

        // Centered Hero Artwork (full circular vinyl on VINYL, rounded cover on other presets)
        val artTop = blockTop
        val artLeft = (w - artSize) / 2f
        val artRect = RectF(artLeft, artTop, artLeft + artSize, artTop + artSize).snap()
        if (isVinyl) {
            drawVinylDisc(
                canvas = canvas,
                centerX = w / 2f,
                centerY = artTop + artSize / 2f,
                radius = artSize / 2f,
                labelColor = palette.accent,
                artworkBitmap = artworkBitmap,
            )
        } else {
            drawRoundedArtwork(
                canvas = canvas,
                rect = artRect,
                radius = if (preset == ShareCardThemePreset.EDITORIAL) 18f else 42f,
                artworkBitmap = artworkBitmap,
                accentColorArgb = palette.accent,
                borderColor = palette.surfaceStroke,
                drawShadow = true,
            )
        }

        // Centered Track Title & Artist
        val metaTop = artRect.bottom + gapToMeta
        drawLayout(canvas, titleLayout, contentLeft, metaTop)

        var cursorY = metaTop + titleLayout.height + 12f
        drawLayout(canvas, artistLayout, contentLeft, cursorY)
        cursorY += artistLayout.height

        // Centered Playback Progress Scrubber
        if (showScrubber) {
            val scrubberW = minOf(contentW, 820f)
            val scrubberLeft = (w - scrubberW) / 2f
            val scrubberRight = scrubberLeft + scrubberW
            val barY = cursorY + scrubberGap
            val progress = if (positionMs > 0L) {
                (positionMs.toFloat() / effectiveDurationMs.toFloat()).coerceIn(0.06f, 0.94f)
            } else {
                0.38f
            }
            val barTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = withAlpha(palette.primaryInk, 42)
            }
            val barFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (preset == ShareCardThemePreset.CHROMA_BLOCK) palette.primaryInk else palette.accent
            }
            val barRect = RectF(scrubberLeft, barY, scrubberRight, barY + 8f).snap()
            canvas.drawRoundRect(barRect, 4f, 4f, barTrackPaint)
            val fillRight = (scrubberLeft + scrubberW * progress).coerceIn(scrubberLeft + 16f, scrubberRight)
            canvas.drawRoundRect(RectF(scrubberLeft, barY, fillRight, barY + 8f).snap(), 4f, 4f, barFillPaint)
            canvas.drawCircle(fillRight, barY + 4f, 10f, barFillPaint)

            val timePaintLeft = crispTextPaint(
                color = palette.tertiaryInk,
                size = 24f,
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL),
            )
            val timePaintRight = crispTextPaint(
                color = palette.tertiaryInk,
                size = 24f,
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL),
                align = Paint.Align.RIGHT,
            )
            val shownPosMs = if (positionMs > 0L) positionMs else (effectiveDurationMs * progress).toLong()
            canvas.drawText(formatDurationMs(shownPosMs), scrubberLeft, barY + 38f, timePaintLeft)
            canvas.drawText(formatDurationMs(effectiveDurationMs), scrubberRight, barY + 38f, timePaintRight)
            cursorY = barY + scrubberTotalH
        }

        // Centered Media Transport Controls (Previous | Pause/Continue | Next) — Lagu card only
        if (showTransportControls) {
            val transportCenterY = cursorY + transportGap + transportCircleSize / 2f
            drawTrackCardTransportControls(
                canvas = canvas,
                centerX = w / 2f,
                centerY = transportCenterY,
                circleDiameter = transportCircleSize,
                isPlaying = isPlaying,
                palette = palette,
            )
        }

        // Signature Footer
        val badge = if (track.isLocalDeviceTrack) "KOLEKSI LOKAL" else "MOOD STREAM"
        drawSignatureFooter(
            canvas = canvas,
            left = contentLeft,
            right = contentRight,
            top = footerTop,
            badgeLabel = badge,
            palette = palette,
            brandLogoBitmap = brandLogoBitmap,
        )
    }

    private fun ShareCardRenderer.drawTrackCardTransportControls(
        canvas: Canvas,
        centerX: Float,
        centerY: Float,
        circleDiameter: Float,
        isPlaying: Boolean,
        palette: CardPalette,
    ) {
        val radius = circleDiameter / 2f
        val sideOffset = circleDiameter * 1.62f
        val skipSize = circleDiameter * 0.44f

        // Center Pause / Continue circular button with high-contrast ink
        val circleFill = palette.primaryInk
        val circleLum = relativeLuminance(circleFill)
        val glyphInk = if (circleLum > 0.35) COLOR_INK_DARK else COLOR_INK_LIGHT

        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = withAlpha(0xFF000000.toInt(), 64)
        }
        canvas.drawCircle(centerX, centerY + 4f, radius, shadowPaint)

        val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = circleFill
        }
        canvas.drawCircle(centerX, centerY, radius, circlePaint)

        val centerGlyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = glyphInk
            style = Paint.Style.FILL
        }
        if (isPlaying) {
            // Pause icon (two rounded vertical bars)
            val barW = circleDiameter * 0.115f
            val barH = circleDiameter * 0.36f
            val barGap = circleDiameter * 0.11f
            val barCorner = barW * 0.45f
            val leftBarRight = centerX - barGap / 2f
            val rightBarLeft = centerX + barGap / 2f
            canvas.drawRoundRect(
                RectF(leftBarRight - barW, centerY - barH / 2f, leftBarRight, centerY + barH / 2f).snap(),
                barCorner,
                barCorner,
                centerGlyphPaint,
            )
            canvas.drawRoundRect(
                RectF(rightBarLeft, centerY - barH / 2f, rightBarLeft + barW, centerY + barH / 2f).snap(),
                barCorner,
                barCorner,
                centerGlyphPaint,
            )
        } else {
            // Play / Continue triangle (optically shifted right slightly)
            val triH = circleDiameter * 0.38f
            val triW = triH * 0.86f
            val triLeft = centerX - triW * 0.40f
            val playPath = Path().apply {
                moveTo(triLeft, centerY - triH / 2f)
                lineTo(triLeft + triW, centerY)
                lineTo(triLeft, centerY + triH / 2f)
                close()
            }
            canvas.drawPath(playPath, centerGlyphPaint)
        }

        // Left (Previous |◀) and Right (Next ▶|) icons
        val skipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = withAlpha(palette.primaryInk, 224)
            style = Paint.Style.FILL
        }
        val barW = skipSize * 0.16f
        val barH = skipSize * 0.74f
        val triW = skipSize * 0.56f
        val triH = skipSize * 0.72f
        val totalSkipW = barW + triW
        val barRadius = barW * 0.45f

        // Previous icon on the left
        val prevCenterX = centerX - sideOffset
        val prevBarLeft = prevCenterX - totalSkipW / 2f
        canvas.drawRoundRect(
            RectF(prevBarLeft, centerY - barH / 2f, prevBarLeft + barW, centerY + barH / 2f).snap(),
            barRadius,
            barRadius,
            skipPaint,
        )
        val prevTriTipX = prevBarLeft + barW
        val prevTriPath = Path().apply {
            moveTo(prevTriTipX, centerY)
            lineTo(prevTriTipX + triW, centerY - triH / 2f)
            lineTo(prevTriTipX + triW, centerY + triH / 2f)
            close()
        }
        canvas.drawPath(prevTriPath, skipPaint)

        // Next icon on the right
        val nextCenterX = centerX + sideOffset
        val nextTriLeft = nextCenterX - totalSkipW / 2f
        val nextTriTipX = nextTriLeft + triW
        val nextTriPath = Path().apply {
            moveTo(nextTriLeft, centerY - triH / 2f)
            lineTo(nextTriTipX, centerY)
            lineTo(nextTriLeft, centerY + triH / 2f)
            close()
        }
        canvas.drawPath(nextTriPath, skipPaint)
        canvas.drawRoundRect(
            RectF(nextTriTipX, centerY - barH / 2f, nextTriTipX + barW, centerY + barH / 2f).snap(),
            barRadius,
            barRadius,
            skipPaint,
        )
    }


    fun ShareCardRenderer.drawVinylDisc(
        canvas: Canvas,
        centerX: Float,
        centerY: Float,
        radius: Float,
        labelColor: Int,
        artworkBitmap: Bitmap?,
    ) {
        // Subtle soft drop shadow beneath the vinyl disc
        val shadowOffsetX = (radius * 0.024f).coerceIn(3f, 10f)
        val shadowOffsetY = (radius * 0.045f).coerceIn(5f, 18f)
        val shadowRadius = radius * 1.08f
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                centerX + shadowOffsetX,
                centerY + shadowOffsetY,
                shadowRadius,
                intArrayOf(0xB8000000.toInt(), 0x5A000000, 0x00000000),
                floatArrayOf(0.70f, 0.89f, 1.0f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(centerX + shadowOffsetX, centerY + shadowOffsetY, shadowRadius, shadowPaint)

        // Deep matte-black outer vinyl body
        val discPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            shader = RadialGradient(
                centerX - radius * 0.22f,
                centerY - radius * 0.22f,
                radius * 1.18f,
                intArrayOf(0xFF262932.toInt(), 0xFF13151A.toInt(), 0xFF090A0D.toInt()),
                floatArrayOf(0f, 0.56f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(centerX, centerY, radius, discPaint)

        // Concentric realistic micro-grooves across the playable surface
        val grooveStep = (radius * 0.028f).coerceIn(2.6f, 8.5f)
        val groovePaintLight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (radius * 0.0045f).coerceIn(0.9f, 1.5f)
            color = 0x1EFFFFFF
        }
        val groovePaintSoft = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (radius * 0.0035f).coerceIn(0.7f, 1.2f)
            color = 0x10FFFFFF
        }
        var grooveIndex = 0
        var grooveR = radius * 0.49f
        while (grooveR < radius * 0.96f) {
            canvas.drawCircle(
                centerX,
                centerY,
                grooveR,
                if (grooveIndex % 2 == 0) groovePaintLight else groovePaintSoft,
            )
            grooveR += grooveStep
            grooveIndex += 1
        }

        // Diagonal subtle specular light sheen across the vinyl surface
        val outerSheenRect = RectF(
            centerX - radius * 0.72f,
            centerY - radius * 0.72f,
            centerX + radius * 0.72f,
            centerY + radius * 0.72f,
        )
        val broadSheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = radius * 0.34f
            color = 0x0DFFFFFF
        }
        val crispSheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = radius * 0.16f
            color = 0x10FFFFFF
        }
        canvas.drawArc(outerSheenRect, -54f, 46f, false, broadSheenPaint)
        canvas.drawArc(outerSheenRect, 126f, 46f, false, broadSheenPaint)
        canvas.drawArc(outerSheenRect, -45f, 26f, false, crispSheenPaint)
        canvas.drawArc(outerSheenRect, 135f, 26f, false, crispSheenPaint)

        // Crisp outer rim highlight
        val outerRimStroke = (radius * 0.008f).coerceIn(1.2f, 2.4f)
        canvas.drawCircle(
            centerX,
            centerY,
            radius - outerRimStroke * 0.5f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = outerRimStroke
                color = 0x36FFFFFF
            },
        )

        // Large, razor-sharp circular center record label with album artwork clipped cleanly into a circle
        val labelRadius = radius * 0.44f
        val labelRect = RectF(
            centerX - labelRadius,
            centerY - labelRadius,
            centerX + labelRadius,
            centerY + labelRadius,
        )
        val save = canvas.save()
        val clip = Path().apply { addCircle(centerX, centerY, labelRadius, Path.Direction.CW) }
        canvas.clipPath(clip)
        if (artworkBitmap != null && !artworkBitmap.isRecycled) {
            drawProgressiveBitmap(canvas, artworkBitmap, centerSquareSrcRect(artworkBitmap), labelRect)
        } else {
            val fallbackLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
                shader = RadialGradient(
                    centerX - labelRadius * 0.25f,
                    centerY - labelRadius * 0.25f,
                    labelRadius * 1.2f,
                    intArrayOf(
                        blendColors(labelColor, AndroidColor.WHITE, 0.22f),
                        labelColor,
                        blendColors(labelColor, COLOR_OBSIDIAN, 0.45f),
                    ),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawCircle(centerX, centerY, labelRadius, fallbackLabelPaint)
        }
        canvas.restoreToCount(save)

        // Thin subtle accent/metallic ring framing the center record label
        val labelRingStroke = (radius * 0.012f).coerceIn(1.5f, 3.2f)
        canvas.drawCircle(
            centerX,
            centerY,
            labelRadius + labelRingStroke * 0.45f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = labelRingStroke
                color = withAlpha(blendColors(labelColor, AndroidColor.WHITE, 0.38f), 196)
            },
        )

        // Realistic center spindle hole with crisp inner dark center and metallic rim
        val spindleRadius = radius * 0.065f
        canvas.drawCircle(
            centerX,
            centerY,
            spindleRadius,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF0A0C10.toInt() },
        )
        canvas.drawCircle(
            centerX,
            centerY,
            spindleRadius,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = (radius * 0.010f).coerceIn(1.4f, 2.8f)
                color = 0x80E4E8F0.toInt()
            },
        )
    }

}