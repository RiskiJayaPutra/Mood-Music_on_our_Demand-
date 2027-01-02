package com.mood.app.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * Unified theme-adaptive Material 3 modal bottom sheet wrapper for MOOD:
 * - Transparent outer host with 24dp rounded inner surface (`MaterialTheme.colorScheme.surface`)
 * - Consistent pill drag handle
 * - Optional vertical scrolling for action/form sheets (`scrollable = false` for `LazyColumn` sheets)
 * - Explicit bottom navigation-bar inset spacer
 * - Animated `hideThen { action() }` helper so every exit slides closed before leaving composition
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MoodModalBottomSheet(
    onDismiss: () -> Unit,
    scrollable: Boolean = true,
    content: @Composable ColumnScope.(hideThen: (() -> Unit) -> Unit) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()

    val hideThen: (() -> Unit) -> Unit = { action ->
        scope.launch {
            runCatching { sheetState.hide() }
            onDismiss()
            action()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        dragHandle = null,
        scrimColor = Color.Black.copy(alpha = 0.56f),
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            color = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
            tonalElevation = 2.dp,
        ) {
            val innerModifier = if (scrollable) {
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            } else {
                Modifier.fillMaxWidth()
            }
            Column(modifier = innerModifier) {
                Spacer(modifier = Modifier.height(10.dp))
                Card(
                    modifier = Modifier
                        .width(44.dp)
                        .height(4.dp)
                        .align(Alignment.CenterHorizontally),
                    shape = RoundedCornerShape(50),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.9f),
                    ),
                ) {}
                Spacer(modifier = Modifier.height(6.dp))
                content(hideThen)
                if (scrollable) {
                    EndOfModalBottomSheet()
                }
            }
        }
    }
}

/** Explicit navigation-bar + IME bottom inset spacer for sheets with zeroed `contentWindowInsets`. */
@Composable
fun EndOfModalBottomSheet() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(
                WindowInsets.navigationBars.union(WindowInsets.ime).asPaddingValues()
                    .calculateBottomPadding() + 14.dp,
            ),
    )
}
