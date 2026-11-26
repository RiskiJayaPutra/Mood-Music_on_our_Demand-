package com.mood.app.domain.model

/**
 * Authenticated user identity exposed to domain and presentation layers.
 */
data class UserProfile(
    val uid: String,
    val email: String?,
    val displayName: String?,
)
