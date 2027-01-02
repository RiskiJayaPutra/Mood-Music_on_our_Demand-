package com.mood.app.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.mood.app.R
import com.mood.app.domain.model.MoodCategory
import com.mood.app.ui.motion.pressScale
import com.mood.app.ui.theme.LocalIsDarkTheme
import com.mood.app.ui.theme.accentColor
import com.mood.app.ui.theme.bestContrastInk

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
    val isDark = LocalIsDarkTheme.current
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier = modifier
            .selectableGroup()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (includeAllOption && onClearMood != null) {
            MoodChip(
                label = stringResource(R.string.cmp_mood_chip_all),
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
                accentColor = mood.accentColor(isLight = !isDark),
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
        targetValue = if (selected) containerColor.bestContrastInk() else MaterialTheme.colorScheme.onSurface,
        animationSpec = tween(durationMillis = 220),
        label = "MoodChipContent",
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) Color.Transparent else MaterialTheme.colorScheme.outline,
        animationSpec = tween(durationMillis = 220),
        label = "MoodChipBorder",
    )

    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .pressScale(interactionSource = interactionSource, pressedScale = 0.95f)
            .selectable(
                selected = selected,
                interactionSource = interactionSource,
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier
                .clip(shape)
                .indication(interactionSource = interactionSource, indication = LocalIndication.current),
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
}
