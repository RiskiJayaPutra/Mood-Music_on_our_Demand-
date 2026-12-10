package com.mood.app.domain.model

/**
 * Page-aware list result decoupling pagination continuation from post-filter list size.
 */
data class PagedResult<T>(
    val items: List<T>,
    val hasNextPage: Boolean,
)
