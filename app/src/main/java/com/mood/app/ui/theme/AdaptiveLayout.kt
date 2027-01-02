package com.mood.app.ui.theme

import androidx.compose.material3.adaptive.WindowAdaptiveInfo
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.window.core.layout.WindowSizeClass

/**
 * Material 3 adaptive window width size classes backed by `androidx.compose.material3.adaptive`
 * [WindowAdaptiveInfo] (`WindowSizeClass.isWidthAtLeastBreakpoint`) with a width-based fallback
 * for unit tests and isolated previews.
 */
enum class MoodWindowWidthClass {
    COMPACT,
    MEDIUM,
    EXPANDED;

    val isWide: Boolean
        get() = this != COMPACT

    val isExpanded: Boolean
        get() = this == EXPANDED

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
        fun fromAdaptiveInfo(adaptiveInfo: WindowAdaptiveInfo): MoodWindowWidthClass {
            val sizeClass = adaptiveInfo.windowSizeClass
            return when {
                sizeClass.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_EXPANDED_LOWER_BOUND) -> EXPANDED
                sizeClass.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_MEDIUM_LOWER_BOUND) -> MEDIUM
                else -> COMPACT
            }
        }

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
