package com.mood.app.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import com.mood.app.domain.recommendation.ArtistInsight
import com.mood.app.domain.recommendation.ListeningInsights
import com.mood.app.domain.recommendation.TimeBucketShare
import com.mood.app.ui.components.ArtworkPaletteSampler.bucketColor
import com.mood.app.ui.components.ArtworkPaletteSampler.shortLabel
import com.mood.app.ui.components.ArtworkPaletteSampler.snap
import com.mood.app.ui.components.ArtworkPaletteSampler.withAlpha
import com.mood.app.ui.components.share.ShareCardAspectRatio
import com.mood.app.ui.components.share.ShareCardThemePreset
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Bento listening insights share card painter extracted from [ShareCardRenderer].
 */
internal object StatsCardPainter {
    fun ShareCardRenderer.drawBentoInsightsLayout(
        canvas: Canvas,
        w: Float,
        h: Float,
        safe: SafeMetrics,
        insights: ListeningInsights,
        userDisplayName: String?,
        palette: CardPalette,
        preset: ShareCardThemePreset,
        aspectRatio: ShareCardAspectRatio,
        artistArtworks: Map<String, Bitmap>,
        trackArtworks: Map<String, Bitmap>,
        brandLogoBitmap: Bitmap?,
    ) {
        val contentLeft = safe.side
        val contentRight = w - safe.side
        val contentW = contentRight - contentLeft
        val gap = if (aspectRatio == ShareCardAspectRatio.SQUARE_1_1) 20f else 26f

        // 1. Header Row: Eyebrow + Optional Display Name Pill
        var cursorY = safe.top
        val eyebrowPaint = crispTextPaint(
            color = palette.secondaryInk,
            size = 24f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
            letterSpacing = 0.16f,
        )
        canvas.drawText("MOOD LISTENING RECAP", contentLeft, cursorY + 28f, eyebrowPaint)

        val cleanName = userDisplayName?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanName != null) {
            drawPillBadge(
                canvas = canvas,
                right = contentRight,
                top = cursorY,
                text = cleanName.take(18),
                bgColor = palette.surfaceFill,
                strokeColor = palette.surfaceStroke,
                textColor = palette.primaryInk,
            )
        }
        cursorY += 60f

        // 2. Hero Bento Tile (Big Minutes + Inline Stat Chips)
        val heroH = when (aspectRatio) {
            ShareCardAspectRatio.STORY_9_16 -> 276f
            ShareCardAspectRatio.FEED_4_5 -> 236f
            ShareCardAspectRatio.SQUARE_1_1 -> 206f
        }
        val heroRect = RectF(contentLeft, cursorY, contentRight, cursorY + heroH).snap()
        drawBentoTile(canvas, heroRect, palette, preset, cornerRadius = 32f)

        val heroPadX = 36f
        val heroNumberPaint = crispTextPaint(
            color = if (preset == ShareCardThemePreset.CHROMA_BLOCK) palette.primaryInk else palette.accent,
            size = if (aspectRatio == ShareCardAspectRatio.SQUARE_1_1) 84f else 108f,
            typeface = Typeface.create(
                if (palette.useSerifHeadline) Typeface.SERIF else Typeface.SANS_SERIF,
                Typeface.BOLD,
            ),
            letterSpacing = -0.03f,
        )
        val heroUnitPaint = crispTextPaint(
            color = palette.primaryInk,
            size = if (aspectRatio == ShareCardAspectRatio.SQUARE_1_1) 30f else 34f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
        )
        val minutesVal = insights.formattedMinutesValue()
        val valWidth = heroNumberPaint.measureText(minutesVal)
        val numBaseline = heroRect.top + if (aspectRatio == ShareCardAspectRatio.SQUARE_1_1) 104f else 132f
        canvas.drawText(minutesVal, heroRect.left + heroPadX, numBaseline, heroNumberPaint)
        canvas.drawText("menit mendengarkan", heroRect.left + heroPadX + valWidth + 18f, numBaseline - 8f, heroUnitPaint)

        // Two sleek stat chips inside hero tile
        val chipTop = heroRect.bottom - 74f
        var chipLeft = heroRect.left + heroPadX
        chipLeft = drawInlineStatChip(
            canvas = canvas,
            left = chipLeft,
            top = chipTop,
            text = "${insights.totalTracksPlayed} pemutaran",
            palette = palette,
        ) + 14f
        val peakBucket = insights.peakBucket
        if (peakBucket != null) {
            drawInlineStatChip(
                canvas = canvas,
                left = chipLeft,
                top = chipTop,
                text = "Puncak: ${peakBucket.title}",
                palette = palette,
            )
        }

        cursorY = heroRect.bottom + gap

        val footerHeight = 76f
        val footerTop = h - safe.bottom - footerHeight
        val availableBodyH = (footerTop - 24f - cursorY).coerceAtLeast(360f)

        if (aspectRatio == ShareCardAspectRatio.SQUARE_1_1) {
            // 2-Column Compact Bento for Square 1:1 (Top Artists Left | Top Tracks Right)
            val colW = (contentW - gap) / 2f
            val leftRect = RectF(contentLeft, cursorY, contentLeft + colW, cursorY + availableBodyH).snap()
            val rightRect = RectF(contentLeft + colW + gap, cursorY, contentRight, cursorY + availableBodyH).snap()
            drawTopArtistsTile(canvas, leftRect, insights.topArtists.take(3), artistArtworks, palette, preset, compact = true)
            drawTopTracksTile(canvas, rightRect, insights.topTracks.take(3), trackArtworks, palette, preset, compact = true)
        } else {
            // Stacked Bento for 9:16 and 4:5 (Top Artists + Top Tracks + Time Distribution Bar)
            val showDistribution = insights.timeDistribution.isNotEmpty()
            val distH = if (showDistribution) {
                if (aspectRatio == ShareCardAspectRatio.STORY_9_16) 172f else 148f
            } else {
                0f
            }
            val listBudgetH = availableBodyH - (if (showDistribution) distH + gap else 0f)
            val artistsH = (listBudgetH - gap) * 0.48f
            val tracksH = listBudgetH - gap - artistsH

            val artistsRect = RectF(contentLeft, cursorY, contentRight, cursorY + artistsH).snap()
            drawTopArtistsTile(canvas, artistsRect, insights.topArtists.take(3), artistArtworks, palette, preset, compact = false)

            val tracksRect = RectF(contentLeft, artistsRect.bottom + gap, contentRight, artistsRect.bottom + gap + tracksH).snap()
            drawTopTracksTile(canvas, tracksRect, insights.topTracks.take(3), trackArtworks, palette, preset, compact = false)

            if (showDistribution) {
                val distRect = RectF(contentLeft, tracksRect.bottom + gap, contentRight, tracksRect.bottom + gap + distH).snap()
                drawTimeDistributionTile(canvas, distRect, insights.timeDistribution, palette, preset)
            }
        }

        drawSignatureFooter(
            canvas = canvas,
            left = contentLeft,
            right = contentRight,
            top = footerTop,
            badgeLabel = "RECAP PERSONAL",
            palette = palette,
            brandLogoBitmap = brandLogoBitmap,
        )
    }

    private fun ShareCardRenderer.drawTopArtistsTile(
        canvas: Canvas,
        rect: RectF,
        topArtists: List<ArtistInsight>,
        artistArtworks: Map<String, Bitmap>,
        palette: CardPalette,
        preset: ShareCardThemePreset,
        compact: Boolean,
    ) {
        drawBentoTile(canvas, rect, palette, preset, cornerRadius = 28f)
        val pad = if (compact) 26f else 34f
        val eyebrowPaint = crispTextPaint(
            color = if (preset == ShareCardThemePreset.CHROMA_BLOCK) palette.secondaryInk else palette.accent,
            size = if (compact) 22f else 24f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
            letterSpacing = 0.14f,
        )
        canvas.drawText("TOP ARTIS", rect.left + pad, rect.top + pad + 20f, eyebrowPaint)

        if (topArtists.isEmpty()) {
            val emptyPaint = crispTextPaint(palette.secondaryInk, 28f, Typeface.DEFAULT)
            canvas.drawText("Belum ada data artis", rect.left + pad, rect.centerY() + 10f, emptyPaint)
            return
        }

        val listTop = rect.top + pad + 44f
        val listBottom = rect.bottom - pad
        val rowCount = topArtists.size.coerceAtLeast(1)
        val rowH = ((listBottom - listTop) / rowCount).coerceAtLeast(68f)
        val avatarSize = (rowH * 0.68f).coerceIn(52f, if (compact) 60f else 74f)

        val rankPaint = crispTextPaint(
            color = palette.tertiaryInk,
            size = if (compact) 22f else 26f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
        )
        val namePaint = crispTextPaint(
            color = palette.primaryInk,
            size = if (compact) 26f else 32f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
        )
        val subPaint = crispTextPaint(
            color = palette.secondaryInk,
            size = if (compact) 20f else 24f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL),
        )

        topArtists.forEachIndexed { idx, artist ->
            val rowCenterY = listTop + rowH * idx + rowH / 2f
            val rankX = rect.left + pad
            canvas.drawText("0${idx + 1}", rankX, rowCenterY + 9f, rankPaint)

            val avatarLeft = rankX + if (compact) 38f else 48f
            val avatarRect = RectF(
                avatarLeft,
                rowCenterY - avatarSize / 2f,
                avatarLeft + avatarSize,
                rowCenterY + avatarSize / 2f,
            ).snap()
            val bmp = artistArtworks[artist.artistName]
            drawCircularAvatar(canvas, avatarRect, bmp, artist.artistName, palette)

            val textLeft = avatarRect.right + if (compact) 16f else 22f
            val textRight = rect.right - pad
            val textWidth = (textRight - textLeft).toInt().coerceAtLeast(100)

            val nameLayout = buildStaticLayout(artist.artistName, namePaint, textWidth, maxLines = 1, lineMult = 1.05f)
            val blockTop = rowCenterY - (nameLayout.height + (if (compact) 22f else 30f)) / 2f
            drawLayout(canvas, nameLayout, textLeft, blockTop)

            val pct = (artist.shareFraction * 100f).roundToInt().coerceIn(1, 100)
            val metaText = if (compact) "${artist.positivePlayCount}x · $pct%" else "${artist.positivePlayCount}x diputar · $pct%"
            val subY = blockTop + nameLayout.height + 4f
            val subLayout = buildStaticLayout(metaText, subPaint, textWidth, maxLines = 1, lineMult = 1.0f)
            drawLayout(canvas, subLayout, textLeft, subY)

            // Share progress bar
            if (!compact) {
                val barTop = subY + subLayout.height + 8f
                val barW = (textRight - textLeft).coerceAtLeast(60f)
                val barBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = withAlpha(palette.primaryInk, 28) }
                val barFg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = if (preset == ShareCardThemePreset.CHROMA_BLOCK) palette.primaryInk else palette.accent
                }
                canvas.drawRoundRect(RectF(textLeft, barTop, textLeft + barW, barTop + 6f).snap(), 3f, 3f, barBg)
                val fillW = (barW * artist.shareFraction.coerceIn(0.08f, 1f))
                canvas.drawRoundRect(RectF(textLeft, barTop, textLeft + fillW, barTop + 6f).snap(), 3f, 3f, barFg)
            }
        }
    }

    private fun ShareCardRenderer.drawTopTracksTile(
        canvas: Canvas,
        rect: RectF,
        topTracks: List<com.mood.app.domain.model.TrackAffinity>,
        trackArtworks: Map<String, Bitmap>,
        palette: CardPalette,
        preset: ShareCardThemePreset,
        compact: Boolean,
    ) {
        drawBentoTile(canvas, rect, palette, preset, cornerRadius = 28f)
        val pad = if (compact) 26f else 34f
        val eyebrowPaint = crispTextPaint(
            color = if (preset == ShareCardThemePreset.CHROMA_BLOCK) palette.secondaryInk else palette.accent,
            size = if (compact) 22f else 24f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
            letterSpacing = 0.14f,
        )
        canvas.drawText("TOP LAGU", rect.left + pad, rect.top + pad + 20f, eyebrowPaint)

        if (topTracks.isEmpty()) {
            val emptyPaint = crispTextPaint(palette.secondaryInk, 28f, Typeface.DEFAULT)
            canvas.drawText("Belum ada lagu teratas", rect.left + pad, rect.centerY() + 10f, emptyPaint)
            return
        }

        val listTop = rect.top + pad + 44f
        val listBottom = rect.bottom - pad
        val rowCount = topTracks.size.coerceAtLeast(1)
        val rowH = ((listBottom - listTop) / rowCount).coerceAtLeast(68f)
        val thumbSize = (rowH * 0.68f).coerceIn(52f, if (compact) 60f else 74f)

        val rankPaint = crispTextPaint(
            color = palette.tertiaryInk,
            size = if (compact) 22f else 26f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
        )
        val titlePaint = crispTextPaint(
            color = palette.primaryInk,
            size = if (compact) 26f else 32f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
        )
        val artistPaint = crispTextPaint(
            color = palette.secondaryInk,
            size = if (compact) 20f else 24f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL),
        )
        val countPaint = crispTextPaint(
            color = palette.tertiaryInk,
            size = 24f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
            align = Paint.Align.RIGHT,
        )

        topTracks.forEachIndexed { idx, affinity ->
            val rowCenterY = listTop + rowH * idx + rowH / 2f
            val rankX = rect.left + pad
            canvas.drawText("0${idx + 1}", rankX, rowCenterY + 9f, rankPaint)

            val thumbLeft = rankX + if (compact) 38f else 48f
            val thumbRect = RectF(
                thumbLeft,
                rowCenterY - thumbSize / 2f,
                thumbLeft + thumbSize,
                rowCenterY + thumbSize / 2f,
            ).snap()
            val bmp = trackArtworks[affinity.track.id]
            drawRoundedArtwork(
                canvas = canvas,
                rect = thumbRect,
                radius = 14f,
                artworkBitmap = bmp,
                accentColorArgb = palette.accent,
                borderColor = palette.surfaceStroke,
                drawShadow = false,
            )

            val countReserve = if (compact) 0f else 74f
            val textLeft = thumbRect.right + if (compact) 16f else 22f
            val textWidth = (rect.right - pad - countReserve - textLeft).toInt().coerceAtLeast(96)
            val titleLayout = buildStaticLayout(affinity.track.title, titlePaint, textWidth, maxLines = 1, lineMult = 1.05f)
            val artistLayout = buildStaticLayout(affinity.track.artistName, artistPaint, textWidth, maxLines = 1, lineMult = 1.05f)
            val blockTop = rowCenterY - (titleLayout.height + 4f + artistLayout.height) / 2f
            drawLayout(canvas, titleLayout, textLeft, blockTop)
            drawLayout(canvas, artistLayout, textLeft, blockTop + titleLayout.height + 4f)

            if (!compact) {
                canvas.drawText("${affinity.positivePlayCount}x", rect.right - pad, rowCenterY + 8f, countPaint)
            }
        }
    }

    private fun ShareCardRenderer.drawTimeDistributionTile(
        canvas: Canvas,
        rect: RectF,
        distribution: List<TimeBucketShare>,
        palette: CardPalette,
        preset: ShareCardThemePreset,
    ) {
        drawBentoTile(canvas, rect, palette, preset, cornerRadius = 28f)
        val pad = 32f
        val eyebrowPaint = crispTextPaint(
            color = palette.secondaryInk,
            size = 22f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
            letterSpacing = 0.14f,
        )
        canvas.drawText("RITME WAKTU DENGAR", rect.left + pad, rect.top + pad + 18f, eyebrowPaint)

        val nonZero = distribution.filter { it.shareFraction > 0.005f }
        if (nonZero.isEmpty()) return

        val barLeft = rect.left + pad
        val barRight = rect.right - pad
        val barTop = rect.top + pad + 38f
        val barHeight = 20f
        val barTotalW = barRight - barLeft
        val segmentGap = 6f
        val usableW = (barTotalW - segmentGap * (nonZero.size - 1).coerceAtLeast(0)).coerceAtLeast(40f)
        val sumFractions = nonZero.sumOf { it.shareFraction.toDouble() }.toFloat().coerceAtLeast(0.01f)

        var segX = barLeft
        nonZero.forEachIndexed { idx, slice ->
            val ratio = (slice.shareFraction / sumFractions).coerceIn(0.05f, 1f)
            val segW = if (idx == nonZero.lastIndex) {
                (barRight - segX).coerceAtLeast(12f)
            } else {
                (usableW * ratio).coerceAtLeast(14f)
            }
            val segColor = bucketColor(slice.bucket, palette.accent, preset)
            val segPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = segColor }
            canvas.drawRoundRect(RectF(segX, barTop, (segX + segW).coerceAtMost(barRight), barTop + barHeight).snap(), 10f, 10f, segPaint)
            segX += segW + segmentGap
        }

        // Legend Row
        val legendY = barTop + barHeight + 36f
        val legendPaint = crispTextPaint(
            color = palette.secondaryInk,
            size = 22f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
        )
        val colStep = barTotalW / nonZero.size.coerceAtLeast(1)
        nonZero.forEachIndexed { idx, slice ->
            val colX = barLeft + colStep * idx
            val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bucketColor(slice.bucket, palette.accent, preset) }
            canvas.drawCircle(colX + 8f, legendY - 7f, 7f, dotPaint)
            val pct = (slice.shareFraction * 100f).roundToInt()
            canvas.drawText("${slice.bucket.shortLabel()} $pct%", colX + 24f, legendY, legendPaint)
        }
    }


    private fun ShareCardRenderer.drawBentoTile(
        canvas: Canvas,
        rect: RectF,
        palette: CardPalette,
        preset: ShareCardThemePreset,
        cornerRadius: Float,
    ) {
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.surfaceFill
        }
        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, fillPaint)

        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = if (preset == ShareCardThemePreset.MIDNIGHT_MINIMAL || preset == ShareCardThemePreset.EDITORIAL) 2f else 1.8f
            color = palette.surfaceStroke
        }
        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, strokePaint)
    }

    private fun ShareCardRenderer.drawInlineStatChip(
        canvas: Canvas,
        left: Float,
        top: Float,
        text: String,
        palette: CardPalette,
    ): Float {
        val textPaint = crispTextPaint(
            color = palette.primaryInk,
            size = 24f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
        )
        val textW = textPaint.measureText(text)
        val chipW = textW + 38f
        val chipH = 48f
        val chipRect = RectF(left, top, left + chipW, top + chipH).snap()
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = withAlpha(palette.primaryInk, 24)
        }
        canvas.drawRoundRect(chipRect, 24f, 24f, fillPaint)
        canvas.drawText(text, chipRect.left + 19f, chipRect.top + 32f, textPaint)
        return chipRect.right
    }

}