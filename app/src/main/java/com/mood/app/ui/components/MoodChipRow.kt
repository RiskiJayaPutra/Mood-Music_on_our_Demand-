package com.mood.app.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.mood.app.domain.model.MoodCategory
import com.mood.app.ui.motion.pressScale
import com.mood.app.ui.theme.MoodColors
import com.mood.app.ui.theme.accentColor

/**
 * Horizontal mood selector strip using lightweight `horizontalScroll` (fixed 6-7 chips,
 * zero LazyRow virtualization overhead) with animated selection colors and tactile press scale.
 */
@Composable
fun MoodChipRow(
    selectedMood: MoodCategory?,
    onMoodSelected: (MoodCategory) -> Unit,
    modifier: Modifier = Modifier,
    includeAllOption: Boolean = false,
    onClearMood: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier = modifier
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (includeAllOption && onClearMood != null) {
            MoodChip(
                label = "Semua",
                selected = selectedMood == null,
                accentColor = MaterialTheme.colorScheme.primary,
                shape = shape,
                onClick = onClearMood,
            )
        }
        MoodCategory.entries.forEach { mood ->
            MoodChip(
                label = mood.label,
                selected = mood == selectedMood,
                accentColor = mood.accentColor(),
                shape = shape,
                onClick = { onMoodSelected(mood) },
            )
        }
    }
}

@Composable
private fun MoodChip(
    label: String,
    selected: Boolean,
    accentColor: Color,
    shape: RoundedCornerShape,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val containerColor by animateColorAsState(
        targetValue = if (selected) accentColor else MaterialTheme.colorScheme.surface,
        animationSpec = tween(durationMillis = 220),
        label = "MoodChipContainer",
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) MoodColors.OnAccent else MaterialTheme.colorScheme.onSurface,
        animationSpec = tween(durationMillis = 220),
        label = "MoodChipContent",
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) Color.Transparent else MaterialTheme.colorScheme.outline,
        animationSpec = tween(durationMillis = 220),
        label = "MoodChipBorder",
    )

    Surface(
        modifier = Modifier
            .pressScale(interactionSource = interactionSource, pressedScale = 0.95f)
            .clip(shape)
            .clickable(
                interactionSource = interactionSource,
                indication = androidx.compose.foundation.LocalIndication.current,
                onClick = onClick,
            ),
        shape = shape,
        color = containerColor,
        contentColor = contentColor,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
        )
    }
}
