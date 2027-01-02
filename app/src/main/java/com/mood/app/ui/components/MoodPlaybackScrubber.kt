package com.mood.app.ui.components

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mood.app.R
import com.mood.app.ui.motion.rememberMoodHaptics
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

/**
 * Shared playback scrubber (`UIUX-035`) used across NowPlaying and FullScreenLyricsOverlay:
 * - Isolated `positionMsFlow` collection (no parent recomposition on 2Hz ticks)
 * - 0s duration guard, tabular numerals (`tnum`), TalkBack `stateDescription`, and drag-start haptic tick
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MoodPlaybackScrubber(
    positionMsFlow: StateFlow<Long>,
    durationMs: Long,
    activeTrackColor: Color,
    thumbColor: Color = MaterialTheme.colorScheme.onSurface,
    inactiveTrackColor: Color = Color.White.copy(alpha = 0.26f),
    labelColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    thumbContainerHeight: Dp = 22.dp,
    sliderTestTag: String? = null,
    onScrubChange: (Long) -> Unit,
    onScrubCommit: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val safeDurationMs = durationMs.coerceAtLeast(1L)
    val livePositionMs by positionMsFlow.collectAsStateWithLifecycle()
    val haptics = rememberMoodHaptics()
    var isSliding by remember { mutableStateOf(false) }
    var pendingCommitMs by remember { mutableStateOf<Long?>(null) }
    var dragFraction by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(pendingCommitMs) {
        val target = pendingCommitMs ?: return@LaunchedEffect
        delay(1_500L)
        if (pendingCommitMs == target) {
            pendingCommitMs = null
        }
    }

    val activePendingMs = pendingCommitMs?.takeIf { abs(livePositionMs - it) > 1_500L }
    val displayedPositionMs = when {
        isSliding -> (dragFraction * safeDurationMs).roundToLong().coerceIn(0L, safeDurationMs)
        activePendingMs != null -> activePendingMs.coerceIn(0L, safeDurationMs)
        else -> livePositionMs.coerceIn(0L, safeDurationMs)
    }
    val sliderFraction = if (isSliding) {
        dragFraction
    } else {
        (displayedPositionMs.toFloat() / safeDurationMs.toFloat()).coerceIn(0f, 1f)
    }
    val formattedCurrent = formatScrubberMillis(displayedPositionMs)
    val formattedTotal = formatScrubberMillis(durationMs.coerceAtLeast(0L))
    val scrubberPositionCd = stringResource(R.string.cmp_scrubber_position_cd)
    val scrubberStateDesc = stringResource(
        R.string.cmp_scrubber_state_desc,
        formattedCurrent,
        formattedTotal,
    )
    val thumbInteractionSource = remember { MutableInteractionSource() }

    Column(modifier = modifier.fillMaxWidth()) {
        Slider(
            value = if (durationMs > 0L) sliderFraction else 0f,
            enabled = durationMs > 0L,
            onValueChange = { fraction ->
                val clamped = fraction.coerceIn(0f, 1f)
                if (!isSliding) {
                    haptics.tick()
                }
                isSliding = true
                pendingCommitMs = null
                dragFraction = clamped
                onScrubChange((clamped * safeDurationMs).roundToLong())
            },
            onValueChangeFinished = {
                val targetMs = (dragFraction * safeDurationMs).roundToLong()
                isSliding = false
                pendingCommitMs = targetMs
                onScrubCommit(targetMs)
            },
            modifier = Modifier
                .fillMaxWidth()
                .then(if (sliderTestTag != null) Modifier.testTag(sliderTestTag) else Modifier)
                .semantics {
                    contentDescription = scrubberPositionCd
                    stateDescription = scrubberStateDesc
                },
            interactionSource = thumbInteractionSource,
            colors = SliderDefaults.colors(
                thumbColor = thumbColor,
                activeTrackColor = activeTrackColor,
                inactiveTrackColor = inactiveTrackColor,
            ),
            track = { sliderState ->
                SliderDefaults.Track(
                    modifier = Modifier.height(4.dp),
                    sliderState = sliderState,
                    colors = SliderDefaults.colors(
                        activeTrackColor = activeTrackColor,
                        inactiveTrackColor = inactiveTrackColor,
                    ),
                    thumbTrackGapSize = 0.dp,
                    drawTick = { _, _ -> },
                    drawStopIndicator = null,
                )
            },
            thumb = {
                SliderDefaults.Thumb(
                    modifier = Modifier
                        .height(thumbContainerHeight)
                        .width(12.dp)
                        .padding(vertical = ((thumbContainerHeight - 12.dp) / 2).coerceAtLeast(0.dp)),
                    thumbSize = DpSize(12.dp, 12.dp),
                    interactionSource = thumbInteractionSource,
                    colors = SliderDefaults.colors(thumbColor = thumbColor),
                )
            },
        )

        Spacer(modifier = Modifier.height(2.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = formattedCurrent,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = labelColor,
            )
            Text(
                text = formattedTotal,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = labelColor,
            )
        }
    }
}

private fun formatScrubberMillis(millis: Long): String {
    val totalSec = (millis / 1_000L).coerceAtLeast(0L)
    val minutes = totalSec / 60L
    val seconds = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", minutes, seconds)
}
