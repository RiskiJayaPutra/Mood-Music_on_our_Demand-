package com.mood.app.feature.search

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Lightweight navigation handoff allowing screens like Now Playing to open Search pre-populated
 * with an artist or keyword without mutating bottom-bar navigation arguments.
 */
@Singleton
class SearchNavigationCoordinator @Inject constructor() {
    private val _pendingQuery = MutableStateFlow<String?>(null)
    val pendingQuery: StateFlow<String?> = _pendingQuery.asStateFlow()

    fun requestSearch(query: String) {
        val cleaned = query.trim()
        if (cleaned.isNotEmpty()) {
            _pendingQuery.value = cleaned
        }
    }

    fun consumePendingQuery(): String? {
        val current = _pendingQuery.value
        if (current != null) {
            _pendingQuery.value = null
        }
        return current
    }
}
