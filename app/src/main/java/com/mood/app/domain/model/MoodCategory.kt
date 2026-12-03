package com.mood.app.domain.model

/**
 * Curated mood categories mapped to Jamendo discovery tags.
 */
enum class MoodCategory(
    val jamendoTag: String,
    val label: String,
) {
    CHILL("chill", "Chill"),
    FOCUS("focus", "Focus"),
    HAPPY("happy", "Happy"),
    SAD("sad", "Sad"),
    ENERGETIC("energetic", "Energetic"),
    ROMANTIC("romantic", "Romantic"),
}
