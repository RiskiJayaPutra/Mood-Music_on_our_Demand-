package com.mood.app.ui.theme

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Lightweight Material 3 window width size classes for adaptive layouts across phones,
 * foldables, and tablets without external library overhead.
 */
enum class MoodWindowWidthClass {
    COMPACT,
    MEDIUM,
    EXPANDED;

    val isWide: Boolean
        get() = this != COMPACT

    val horizontalGutter: Dp
        get() = when (this) {
            COMPACT -> MoodSpacing.md
            MEDIUM -> MoodSpacing.xl
            EXPANDED -> MoodSpacing.xxl
        }

    val browseGridColumns: Int
        get() = when (this) {
            COMPACT -> 2
            MEDIUM -> 3
            EXPANDED -> 4
        }

    val jumpBackInColumns: Int
        get() = when (this) {
            COMPACT -> 2
            MEDIUM -> 3
            EXPANDED -> 4
        }

    val detailContentMaxWidth: Dp
        get() = when (this) {
            COMPACT -> Dp.Unspecified
            MEDIUM -> 780.dp
            EXPANDED -> 960.dp
        }

    companion object {
        fun fromWidth(maxWidth: Dp): MoodWindowWidthClass = when {
            maxWidth >= 840.dp -> EXPANDED
            maxWidth >= 600.dp -> MEDIUM
            else -> COMPACT
        }
    }
}

val LocalWindowWidthClass = staticCompositionLocalOf { MoodWindowWidthClass.COMPACT }

/** True when a foldable device is half-opened with a horizontal hinge (tabletop posture, `UIUX-042`). */
val LocalIsTabletopPosture = staticCompositionLocalOf { false }
