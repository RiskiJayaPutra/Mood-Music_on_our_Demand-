package com.mood.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mood.app.R

/**
 * Reusable `@Stable` multi-select state holder keyed by stable item IDs (never list indices).
 * All additions flow through a single private [add] funnel so [maxSelection] cannot be bypassed.
 */
@Stable
class SelectionModeState(
    val maxSelection: Int = MAX_SELECTION,
) {
    var isActive by mutableStateOf(false)
        private set

    private var _selected by mutableStateOf<Set<String>>(emptySet())
    val selectedIds: List<String> get() = _selected.toList()
    val count: Int get() = _selected.size
    val isFull: Boolean get() = _selected.size >= maxSelection

    fun isSelected(id: String): Boolean = id in _selected

    /**
     * Enters selection mode with [id] selected. Returns `false` if [maxSelection] cap was hit.
     */
    fun start(id: String): Boolean {
        if (id.isBlank()) return false
        isActive = true
        return add(id)
    }

    /**
     * Toggles [id] while active. Removing the last item exits selection mode so the user is
     * never stranded in an empty action bar. Returns `false` only if [maxSelection] cap was hit.
     */
    fun toggle(id: String): Boolean {
        if (!isActive) return start(id)
        if (id in _selected) {
            _selected = _selected - id
            if (_selected.isEmpty()) {
                exit()
            }
            return true
        }
        return add(id)
    }

    /**
     * Selects up to [maxSelection] distinct candidates, or clears selection while staying active
     * if every reachable candidate is already selected. Returns `false` if truncated by cap.
     */
    fun toggleSelectAll(ids: List<String>): Boolean {
        val candidates = ids.filter { it.isNotBlank() }.distinct()
        if (candidates.isEmpty()) return true
        isActive = true
        val reachable = candidates.take(maxSelection)
        val everythingReachablePicked = reachable.all { it in _selected }
        if (everythingReachablePicked) {
            _selected = emptySet()
            return true
        }
        for (id in candidates) {
            if (!add(id)) return false
        }
        return true
    }

    /** Removes any selected IDs that no longer exist in the backing list. */
    fun pruneMissing(validIds: Set<String>) {
        if (!isActive) return
        val retained = _selected.filterTo(LinkedHashSet()) { it in validIds }
        if (retained.size != _selected.size) {
            _selected = retained
        }
        if (_selected.isEmpty()) {
            exit()
        }
    }

    fun exit() {
        _selected = emptySet()
        isActive = false
    }

    /** Single private choke-point for all insertions so [maxSelection] always holds. */
    private fun add(id: String): Boolean {
        if (id.isBlank() || id in _selected) return true
        if (isFull) return false
        _selected = _selected + id
        return true
    }

    companion object {
        const val MAX_SELECTION = 200
    }
}

@Composable
fun rememberSelectionModeState(
    maxSelection: Int = SelectionModeState.MAX_SELECTION,
): SelectionModeState = remember(maxSelection) { SelectionModeState(maxSelection) }

data class BulkActionSpec(
    val label: String,
    val icon: ImageVector,
    val isDestructive: Boolean = false,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

@Composable
fun ContextualSelectionTopBar(
    selectedCount: Int,
    allSelected: Boolean,
    onClose: () -> Unit,
    onToggleSelectAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 4.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.cmp_selection_exit_cd),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = stringResource(R.string.cmp_selection_count, selectedCount),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onToggleSelectAll) {
                Icon(
                    imageVector = Icons.Rounded.DoneAll,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    stringResource(
                        if (allSelected) R.string.cmp_selection_deselect_all else R.string.cmp_selection_select_all,
                    ),
                )
            }
        }
    }
}

@Composable
fun BulkActionBar(
    actions: List<BulkActionSpec>,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 6.dp,
        shadowElevation = 6.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            actions.forEach { action ->
                val colors = if (action.isDestructive) {
                    ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    )
                } else {
                    ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    )
                }
                FilledTonalButton(
                    onClick = action.onClick,
                    enabled = action.enabled,
                    colors = colors,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = action.icon,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = action.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
