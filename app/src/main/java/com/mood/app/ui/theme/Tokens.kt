package com.mood.app.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/**
 * 4pt/8pt spatial scale for MOOD UI layout and component rhythm.
 */
object MoodSpacing {
    val xxs = 4.dp
    val xs = 8.dp
    val sm = 12.dp
    val md = 16.dp
    val lg = 20.dp
    val xl = 24.dp
    val xxl = 32.dp
}

/**
 * Three-tier horizontal gutter system across standard feeds, modal sheets, and immersive player views.
 */
object MoodLayout {
    val gutterFeed = 16.dp
    val gutterSheet = 20.dp
    val gutterImmersive = 24.dp
    val minTouchTarget = 48.dp
}

/**
 * Governed icon sizing scale across inline badges, list rows, navigation actions, and hero controls.
 */
object MoodIconSizes {
    val badge = 14.dp
    val inline = 18.dp
    val row = 20.dp
    val action = 24.dp
    val hero = 32.dp
}

/**
 * Six-step Material 3 shape ramp wired into [MoodTheme].
 */
val MoodShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(24.dp),
)
