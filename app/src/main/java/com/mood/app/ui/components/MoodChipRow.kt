package com.mood.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.mood.app.domain.model.MoodCategory
import com.mood.app.ui.theme.MoodColors
import com.mood.app.ui.theme.accentColor

/**
 * Horizontal mood selector strip keeping fixed geometry across selection states so chips never
 * reflow when tapped.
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
    LazyRow(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (includeAllOption && onClearMood != null) {
            item(key = "mood-all") {
                val selected = selectedMood == null
                MoodChip(
                    label = "Semua",
                    selected = selected,
                    accentColor = MaterialTheme.colorScheme.primary,
                    shape = shape,
                    onClick = onClearMood,
                )
            }
        }
        items(
            items = MoodCategory.entries,
            key = { mood -> mood.name },
        ) { mood ->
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
    val containerColor = if (selected) accentColor else MaterialTheme.colorScheme.surface
    val contentColor = if (selected) MoodColors.OnAccent else MaterialTheme.colorScheme.onSurface
    val border = if (selected) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outline)

    Surface(
        modifier = Modifier
            .clip(shape)
            .clickable(onClick = onClick),
        shape = shape,
        color = containerColor,
        contentColor = contentColor,
        border = border,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
        )
    }
}
