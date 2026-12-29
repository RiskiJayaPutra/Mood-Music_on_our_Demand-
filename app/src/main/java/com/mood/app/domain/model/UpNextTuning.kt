package com.mood.app.domain.model

/**
 * Interactive session-level tuning controls for the auto-generated "Up Next" recommendation wave.
 */
enum class UpNextTuning(val label: String) {
    BALANCED("Semua"),
    CHILLER("Lebih Santai"),
    UPBEAT("Lebih Upbeat"),
    DISCOVERY("Lagu Baru"),
    FOCUS_ARTIST("Fokus Artis Ini"),
}
