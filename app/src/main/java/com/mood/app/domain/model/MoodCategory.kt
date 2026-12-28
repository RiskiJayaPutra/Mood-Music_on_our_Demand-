package com.mood.app.domain.model

/**
 * Curated mood categories used across discovery feeds and mood mixing.
 */
enum class MoodCategory(
    val label: String,
) {
    CHILL("Chill"),
    FOCUS("Focus"),
    HAPPY("Happy"),
    SAD("Sad"),
    ENERGETIC("Energetic"),
    ROMANTIC("Romantic"),
}
